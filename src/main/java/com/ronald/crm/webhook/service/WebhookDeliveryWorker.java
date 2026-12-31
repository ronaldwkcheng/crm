package com.ronald.crm.webhook.service;

import com.ronald.crm.webhook.config.WebhookAsyncConfig;
import com.ronald.crm.webhook.service.WebhookDeliveryQueue.ClaimedDelivery;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Sends stored webhook deliveries off the request thread, so a slow or unreachable subscriber never
 * slows down or fails the CRM write that produced the event. Normally triggered right after that write
 * commits; {@link #pollDueDeliveries} picks up whatever that missed (app restarted, executor queue full,
 * lease expired) and every scheduled retry.
 *
 * <p>Delivery is at least once: if the app stops after the subscriber got the request but before the
 * outcome is recorded, it is sent again under the same {@link #DELIVERY_ID_HEADER}. A failed attempt is
 * sent again later, by the poll, for as long as {@link WebhookRetryPolicy} says so.
 */
@Service
public class WebhookDeliveryWorker {

    public static final String DELIVERY_ID_HEADER = "X-Webhook-Delivery-Id";

    private static final int POLL_BATCH_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryWorker.class);

    private final WebhookDeliveryQueue queue;
    private final WebhookRetryPolicy retryPolicy;
    private final RestClient webhookRestClient;
    private final Executor executor;

    public WebhookDeliveryWorker(WebhookDeliveryQueue queue, WebhookRetryPolicy retryPolicy, RestClient webhookRestClient,
                                 @Qualifier(WebhookAsyncConfig.EXECUTOR_BEAN_NAME) Executor executor) {
        this.queue = queue;
        this.retryPolicy = retryPolicy;
        this.webhookRestClient = webhookRestClient;
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${crm.webhook.poll-interval:PT5S}", initialDelayString = "${crm.webhook.poll-interval:PT5S}")
    public void pollDueDeliveries() {
        submit(queue.findDueIds(POLL_BATCH_SIZE));
    }

    /** Submitting the same delivery twice is harmless: only one attempt can claim it. */
    public void submit(List<Long> deliveryIds) {
        for (Long id : deliveryIds) {
            try {
                executor.execute(() -> deliver(id));
            } catch (RejectedExecutionException ex) {
                log.debug("Webhook executor is full, leaving the remaining deliveries for the next poll: deliveryId={}", id);
                return;
            }
        }
    }

    void deliver(Long deliveryId) {
        queue.claim(deliveryId).ifPresent(this::send);
    }

    private void send(ClaimedDelivery delivery) {
        Result result = post(delivery);
        boolean recorded;
        if (result.error() == null) {
            recorded = queue.recordSuccess(delivery, result.httpStatus());
        } else {
            Instant retryAt = !result.sendable() ? null : retryPolicy
                    .nextAttemptAt(delivery.attempt(), result.httpStatus(), result.retryAfter(), Instant.now())
                    .orElse(null);
            log.warn("Webhook delivery failed, {}: deliveryId={}, attempt={}, webhookId={}, eventType={}, url={}: {}",
                    retryAt == null ? "giving up" : "retrying at " + retryAt,
                    delivery.id(), delivery.attempt(), delivery.webhookId(), delivery.eventType(), delivery.url(), result.error());
            recorded = queue.recordFailure(delivery, result.httpStatus(), result.error(), retryAt);
        }
        if (!recorded) {
            log.debug("Webhook delivery outcome not recorded, it was deleted or taken over by a later attempt: deliveryId={}, attempt={}",
                    delivery.id(), delivery.attempt());
        }
    }

    /** Never throws: an attempt without a recorded outcome would be repeated whenever its lease expires. */
    private Result post(ClaimedDelivery delivery) {
        try {
            HttpStatusCode status = webhookRestClient.post()
                    .uri(delivery.url())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(DELIVERY_ID_HEADER, delivery.id().toString())
                    .body(delivery.payload().getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .toBodilessEntity()
                    .getStatusCode();
            // RestClient only throws for 4xx/5xx; a redirect is not followed for a POST, so nobody got the event.
            String error = status.is2xxSuccessful() ? null : "Unexpected response status " + status.value();
            return new Result(status.value(), error, null, true);
        } catch (RestClientResponseException ex) {
            HttpHeaders headers = ex.getResponseHeaders();
            return new Result(ex.getStatusCode().value(), ex.getMessage(),
                    headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER), true);
        } catch (RestClientException ex) {
            return new Result(null, ex.toString(), null, true);
        } catch (RuntimeException ex) {
            return new Result(null, ex.toString(), null, false);
        }
    }

    /**
     * @param httpStatus null when there was no response
     * @param error      null when the subscriber accepted the delivery
     * @param sendable   false when no request could even be made, e.g. for an unusable URL
     */
    private record Result(Integer httpStatus, String error, String retryAfter, boolean sendable) {
    }
}
