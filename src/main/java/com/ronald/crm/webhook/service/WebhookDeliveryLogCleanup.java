package com.ronald.crm.webhook.service;

import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import com.ronald.crm.webhook.repository.WebhookDeliveryRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deletes old rows from the webhook delivery log, which would otherwise grow without limit and keep
 * property values from the payloads forever. Unsuccessful deliveries, including those left
 * {@code PENDING} by a restart, are kept longer since they are the ones worth investigating.
 *
 * <p>Safe to run on several app instances at once: whichever comes second finds nothing left to delete.
 */
@Component
public class WebhookDeliveryLogCleanup {

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryLogCleanup.class);

    private final WebhookDeliveryRepository webhookDeliveryRepository;
    private final Duration succeededRetention;
    private final Duration unsuccessfulRetention;

    public WebhookDeliveryLogCleanup(WebhookDeliveryRepository webhookDeliveryRepository,
                                     @Value("${crm.webhook.log.succeeded-retention:7d}") Duration succeededRetention,
                                     @Value("${crm.webhook.log.unsuccessful-retention:30d}") Duration unsuccessfulRetention) {
        this.webhookDeliveryRepository = webhookDeliveryRepository;
        this.succeededRetention = succeededRetention;
        this.unsuccessfulRetention = unsuccessfulRetention;
    }

    @Scheduled(cron = "${crm.webhook.log.cleanup-cron:0 0 3 * * *}")
    @Transactional
    public void deleteOldDeliveries() {
        Instant now = Instant.now();
        int succeeded = webhookDeliveryRepository.deleteCreatedBefore(
                List.of(WebhookDeliveryStatus.SUCCEEDED), now.minus(succeededRetention));
        int unsuccessful = webhookDeliveryRepository.deleteCreatedBefore(
                List.of(WebhookDeliveryStatus.FAILED, WebhookDeliveryStatus.PENDING), now.minus(unsuccessfulRetention));
        log.info("Webhook delivery log cleaned up: {} succeeded and {} unsuccessful deliveries deleted", succeeded, unsuccessful);
    }
}
