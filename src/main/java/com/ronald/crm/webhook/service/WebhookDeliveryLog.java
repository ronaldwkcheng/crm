package com.ronald.crm.webhook.service;

import com.ronald.crm.webhook.domain.WebhookDelivery;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.repository.WebhookDeliveryRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records what happened to each webhook delivery. Purely a record: nothing is ever sent because of it.
 * Every method is its own short transaction, so no database connection is held while sending or
 * waiting for a retry.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class WebhookDeliveryLog {

    private static final int MAX_ERROR_LENGTH = 1000;

    private final WebhookDeliveryRepository webhookDeliveryRepository;

    /** @return the new delivery's id */
    public Long create(Long webhookId, WebhookEventType eventType, String payload) {
        WebhookDelivery delivery = new WebhookDelivery();
        delivery.setWebhookId(webhookId);
        delivery.setEventType(eventType);
        delivery.setPayload(payload);
        return webhookDeliveryRepository.save(delivery).getId();
    }

    /** @return false if the delivery should be abandoned because its webhook was deleted meanwhile */
    public boolean attemptStarted(Long deliveryId) {
        return webhookDeliveryRepository.incrementAttemptCount(deliveryId, Instant.now()) == 1;
    }

    /** @param httpStatus null when there was no response */
    public void attemptFailed(Long deliveryId, Integer httpStatus, String error) {
        update(deliveryId, WebhookDeliveryStatus.PENDING, httpStatus, error);
    }

    public void succeeded(Long deliveryId, int httpStatus) {
        update(deliveryId, WebhookDeliveryStatus.SUCCEEDED, httpStatus, null);
    }

    /** @param httpStatus null when there was no response */
    public void gaveUp(Long deliveryId, Integer httpStatus, String error) {
        update(deliveryId, WebhookDeliveryStatus.FAILED, httpStatus, error);
    }

    private void update(Long deliveryId, WebhookDeliveryStatus status, Integer httpStatus, String error) {
        String truncated = error != null && error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        webhookDeliveryRepository.updateOutcome(deliveryId, status, httpStatus, truncated, Instant.now());
    }
}
