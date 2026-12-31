package com.ronald.crm.webhook.service;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Semaphore;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Sends one webhook delivery, retrying temporary failures with Spring's {@link Retryable}. The calling
 * thread sleeps between attempts, for minutes in total, so this must only be called on a virtual thread.
 */
@Service
@RequiredArgsConstructor
public class WebhookSender {

    public static final String DELIVERY_ID_HEADER = "X-Webhook-Delivery-Id";

    /** Requests in flight at once; without it, virtual threads would send any burst all at the same time. */
    private static final int MAX_CONCURRENT_REQUESTS = 20;

    private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);

    private final WebhookDeliveryLog deliveryLog;
    private final RestClient webhookRestClient;
    private final Semaphore requestPermits = new Semaphore(MAX_CONCURRENT_REQUESTS);

    /**
     * Returns once the subscriber accepted the delivery, or its webhook was deleted.
     *
     * @throws WebhookSendException the last failure, when it is not temporary or no retries are left
     */
    @Retryable(predicate = TemporaryWebhookFailurePredicate.class,
            maxRetriesString = "${crm.webhook.retry.max-retries:3}",
            delayString = "${crm.webhook.retry.delay:30s}",
            multiplierString = "${crm.webhook.retry.multiplier:4}",
            maxDelayString = "${crm.webhook.retry.max-delay:6m}",
            jitterString = "${crm.webhook.retry.jitter:6s}")
    public void send(Long deliveryId, String url, String payload) {
        // Held for this attempt only, never while waiting for the next one.
        requestPermits.acquireUninterruptibly();
        try {
            if (deliveryLog.attemptStarted(deliveryId)) {
                int httpStatus = post(deliveryId, url, payload);
                deliveryLog.succeeded(deliveryId, httpStatus);
            }
        } catch (WebhookSendException ex) {
            log.warn("Webhook delivery attempt failed: deliveryId={}, url={}: {}", deliveryId, url, ex.getMessage());
            deliveryLog.attemptFailed(deliveryId, ex.httpStatus(), ex.getMessage());
            throw ex;
        } finally {
            requestPermits.release();
        }
    }

    private int post(Long deliveryId, String url, String payload) {
        HttpStatusCode status;
        try {
            status = webhookRestClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(DELIVERY_ID_HEADER, deliveryId.toString())
                    .body(payload.getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .toBodilessEntity()
                    .getStatusCode();
        } catch (RuntimeException ex) {
            throw WebhookSendException.of(ex);
        }
        // RestClient only throws for 4xx/5xx; a redirect is not followed for a POST, so nobody got the event.
        if (!status.is2xxSuccessful()) {
            throw WebhookSendException.ofStatus(status.value(), "Unexpected response status " + status.value(), null);
        }
        return status.value();
    }
}
