package com.ronald.crm.webhook.service;

import com.ronald.crm.webhook.config.WebhookAsyncConfig;
import com.ronald.crm.webhook.domain.WebhookEventType;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Delivers a webhook event to every URL subscribed to it. Runs off the request thread and after the
 * triggering transaction has already committed (see {@code WebhookEventListener}), so a slow or
 * unreachable subscriber never slows down or fails the CRM write that produced the event.
 *
 * <p>Best-effort by design: deliveries and their pending retries live in memory only, so those in
 * progress when the app stops are lost. They stay {@code PENDING} in the {@link WebhookDeliveryLog}.
 */
@Service
public class WebhookDispatchService {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatchService.class);

    private final WebhookService webhookService;
    private final WebhookDeliveryLog deliveryLog;
    private final WebhookSender webhookSender;
    private final ObjectMapper objectMapper;
    private final TaskExecutor sendExecutor;

    public WebhookDispatchService(WebhookService webhookService, WebhookDeliveryLog deliveryLog, WebhookSender webhookSender,
                                  ObjectMapper objectMapper,
                                  @Qualifier(WebhookAsyncConfig.SEND_EXECUTOR_BEAN_NAME) TaskExecutor sendExecutor) {
        this.webhookService = webhookService;
        this.deliveryLog = deliveryLog;
        this.webhookSender = webhookSender;
        this.objectMapper = objectMapper;
        this.sendExecutor = sendExecutor;
    }

    @Async(WebhookAsyncConfig.EXECUTOR_BEAN_NAME)
    public void dispatch(WebhookEventType eventType, String schemaInternalName, Object payload) {
        deliver(eventType, webhookService.findSubscribers(eventType, schemaInternalName), payload);
    }

    /**
     * Delivers many payloads to subscribers that were already looked up, taking up only one place in the
     * executor's queue.
     */
    @Async(WebhookAsyncConfig.EXECUTOR_BEAN_NAME)
    public void dispatchAll(WebhookEventType eventType, List<WebhookSubscriber> subscribers, List<?> payloads) {
        payloads.forEach(payload -> deliver(eventType, subscribers, payload));
    }

    private void deliver(WebhookEventType eventType, List<WebhookSubscriber> subscribers, Object payload) {
        for (WebhookSubscriber subscriber : subscribers) {
            String json = objectMapper.writeValueAsString(payload);
            Long deliveryId = deliveryLog.create(subscriber.id(), eventType, json);
            try {
                sendExecutor.execute(() -> send(deliveryId, subscriber, json));
            } catch (TaskRejectedException ex) {
                log.warn("Webhook delivery dropped, too many are in progress: deliveryId={}, webhookId={}", deliveryId, subscriber.id());
                deliveryLog.gaveUp(deliveryId, null, "Not sent: too many deliveries in progress");
            }
        }
    }

    private void send(Long deliveryId, WebhookSubscriber subscriber, String json) {
        try {
            webhookSender.send(deliveryId, subscriber.url(), json);
        } catch (WebhookSendException ex) {
            log.warn("Webhook delivery given up: deliveryId={}, webhookId={}, url={}: {}",
                    deliveryId, subscriber.id(), subscriber.url(), ex.getMessage());
            deliveryLog.gaveUp(deliveryId, ex.httpStatus(), ex.getMessage());
        }
    }
}
