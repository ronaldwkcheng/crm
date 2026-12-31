package com.ronald.crm.webhook.service;

import com.ronald.crm.webhook.domain.Webhook;
import com.ronald.crm.webhook.domain.WebhookDelivery;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookDeliveryRepository;
import com.ronald.crm.webhook.repository.WebhookRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * The stored queue of webhook deliveries. Every method is one short transaction; sending happens
 * between {@link #claim} and recording the outcome, in {@code WebhookDeliveryWorker}, so no database
 * connection is held while waiting for a subscriber.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class WebhookDeliveryQueue {

    /**
     * How long a claimed delivery is left alone before it counts as abandoned (e.g. the app stopped
     * mid-send) and may be sent again. Must stay well above {@code WebhookClientConfig}'s timeouts.
     */
    static final Duration LEASE = Duration.ofSeconds(60);

    private static final int MAX_ERROR_LENGTH = 1000;

    private final WebhookDeliveryRepository webhookDeliveryRepository;
    private final WebhookRepository webhookRepository;
    private final WebhookService webhookService;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    /** @param attempt this claim's attempt number, which its outcome must be recorded under */
    public record ClaimedDelivery(Long id, int attempt, Long webhookId, String url, WebhookEventType eventType, String payload) {
    }

    /** Stores one delivery per subscriber. Must join the instance write's transaction, hence MANDATORY. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(WebhookEventType eventType, String schemaInternalName, Object payload) {
        List<WebhookSubscriber> subscribers = webhookService.findSubscribers(eventType, schemaInternalName);
        if (subscribers.isEmpty()) {
            return;
        }
        String json = objectMapper.writeValueAsString(payload);
        Instant now = Instant.now();
        List<WebhookDelivery> deliveries = subscribers.stream()
                .map(subscriber -> newDelivery(subscriber.id(), eventType, json, now))
                .toList();
        List<Long> ids = webhookDeliveryRepository.saveAll(deliveries).stream().map(WebhookDelivery::getId).toList();
        eventPublisher.publishEvent(new WebhookDeliveriesQueuedEvent(ids));
    }

    @Transactional(readOnly = true)
    public List<Long> findDueIds(int limit) {
        return webhookDeliveryRepository.findDueIds(WebhookDeliveryStatus.PENDING, Instant.now(), Limit.of(limit));
    }

    /** Takes a due delivery for one attempt; empty if there is nothing to send. */
    public Optional<ClaimedDelivery> claim(Long id) {
        Instant now = Instant.now();
        if (webhookDeliveryRepository.claim(id, now, now.plus(LEASE)) == 0) {
            return Optional.empty();
        }
        WebhookDelivery delivery = webhookDeliveryRepository.findById(id).orElseThrow();
        Optional<Webhook> webhook = webhookRepository.findById(delivery.getWebhookId());
        if (webhook.isEmpty()) {
            // Stored from a cached subscriber list just as its webhook was being deleted.
            webhookDeliveryRepository.delete(delivery);
            return Optional.empty();
        }
        return Optional.of(new ClaimedDelivery(id, delivery.getAttemptCount(), delivery.getWebhookId(),
                webhook.get().getUrl(), delivery.getEventType(), delivery.getPayload()));
    }

    /** @return false if the attempt lost its lease meanwhile, so its outcome was not recorded */
    public boolean recordSuccess(ClaimedDelivery delivery, int httpStatus) {
        return record(delivery, WebhookDeliveryStatus.SUCCEEDED, Instant.now(), httpStatus, null);
    }

    /**
     * @param retryAt when to send again, or null to give up
     * @return false if the attempt lost its lease meanwhile, so its outcome was not recorded
     */
    public boolean recordFailure(ClaimedDelivery delivery, Integer httpStatus, String error, Instant retryAt) {
        return retryAt == null
                ? record(delivery, WebhookDeliveryStatus.FAILED, Instant.now(), httpStatus, error)
                : record(delivery, WebhookDeliveryStatus.PENDING, retryAt, httpStatus, error);
    }

    private boolean record(ClaimedDelivery delivery, WebhookDeliveryStatus status, Instant nextAttemptAt, Integer httpStatus, String error) {
        String truncated = error != null && error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        return webhookDeliveryRepository.recordOutcome(
                delivery.id(), delivery.attempt(), status, nextAttemptAt, httpStatus, truncated, Instant.now()) == 1;
    }

    private static WebhookDelivery newDelivery(Long webhookId, WebhookEventType eventType, String json, Instant now) {
        WebhookDelivery delivery = new WebhookDelivery();
        delivery.setWebhookId(webhookId);
        delivery.setEventType(eventType);
        delivery.setPayload(json);
        delivery.setNextAttemptAt(now);
        return delivery;
    }
}
