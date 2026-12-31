package com.ronald.crm.webhook.service;

import com.ronald.crm.webhook.config.WebhookAsyncConfig;
import com.ronald.crm.webhook.domain.WebhookDeliveryStatus;
import com.ronald.crm.webhook.service.WebhookDeliveryQueue.ClaimedDelivery;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Sends stored webhook deliveries off the request thread, so a slow or unreachable subscriber never
 * slows down or fails the CRM write that produced the event. Normally triggered right after that write
 * commits; {@link #pollDueDeliveries} picks up whatever that missed (app restarted, executor queue full,
 * lease expired).
 *
 * <p>Delivery is at least once: if the app stops after the subscriber got the request but before the
 * outcome is recorded, it is sent again under the same {@link #DELIVERY_ID_HEADER}. A failed attempt is
 * recorded as {@code FAILED} and not retried yet.
 */
@Service
public class WebhookDeliveryWorker {

    public static final String DELIVERY_ID_HEADER = "X-Webhook-Delivery-Id";

    private static final int POLL_BATCH_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryWorker.class);

    private final WebhookDeliveryQueue queue;
    private final RestClient webhookRestClient;
    private final Executor executor;

    public WebhookDeliveryWorker(WebhookDeliveryQueue queue, RestClient webhookRestClient,
                                 @Qualifier(WebhookAsyncConfig.EXECUTOR_BEAN_NAME) Executor executor) {
        this.queue = queue;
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
        Integer httpStatus = null;
        String error = null;
        try {
            HttpStatusCode status = webhookRestClient.post()
                    .uri(delivery.url())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(DELIVERY_ID_HEADER, delivery.id().toString())
                    .body(delivery.payload().getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .toBodilessEntity()
                    .getStatusCode();
            httpStatus = status.value();
            // RestClient only throws for 4xx/5xx; a redirect is not followed for a POST, so nobody got the event.
            if (!status.is2xxSuccessful()) {
                error = "Unexpected response status " + httpStatus;
            }
        } catch (RestClientResponseException ex) {
            httpStatus = ex.getStatusCode().value();
            error = ex.getMessage();
        } catch (RuntimeException ex) {
            error = ex.toString();
        }

        if (error != null) {
            log.warn("Webhook delivery failed: deliveryId={}, webhookId={}, eventType={}, url={}: {}",
                    delivery.id(), delivery.webhookId(), delivery.eventType(), delivery.url(), error);
        }
        WebhookDeliveryStatus outcome = error == null ? WebhookDeliveryStatus.SUCCEEDED : WebhookDeliveryStatus.FAILED;
        if (!queue.recordOutcome(delivery, outcome, httpStatus, error)) {
            log.debug("Webhook delivery outcome not recorded, it was deleted or taken over by a later attempt: deliveryId={}, attempt={}",
                    delivery.id(), delivery.attempt());
        }
    }
}
