package com.ronald.crm.webhook.service;

import com.ronald.crm.webhook.config.WebhookAsyncConfig;
import com.ronald.crm.webhook.domain.WebhookEventType;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Delivers a webhook event to every URL subscribed to it. Runs off the request thread (see
 * {@link WebhookAsyncConfig}) and after the triggering transaction has already committed (see
 * {@code WebhookEventListener}), so a slow or unreachable subscriber never slows down or fails the
 * CRM write that produced the event. Delivery is best-effort: a failed POST is logged, not retried.
 */
@Service
@RequiredArgsConstructor
public class WebhookDispatchService {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatchService.class);

    private final WebhookService webhookService;
    private final RestClient webhookRestClient;

    @Async(WebhookAsyncConfig.EXECUTOR_BEAN_NAME)
    public void dispatch(WebhookEventType eventType, String schemaInternalName, Object payload) {
        List<WebhookSubscriber> subscribers = webhookService.findSubscribers(eventType, schemaInternalName);
        for (WebhookSubscriber subscriber : subscribers) {
            try {
                webhookRestClient.post()
                        .uri(subscriber.url())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
            } catch (RestClientException ex) {
                log.warn("Webhook delivery failed: webhookId={}, eventType={}, url={}: {}",
                        subscriber.id(), eventType, subscriber.url(), ex.getMessage());
            }
        }
    }
}
