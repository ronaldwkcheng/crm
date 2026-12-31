package com.ronald.crm.webhook.listener;

import com.ronald.crm.common.config.CacheNames;
import com.ronald.crm.instance.event.SchemaInstancesDeletedEvent;
import com.ronald.crm.metadata.event.SchemaDeletedEvent;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.service.WebhookDispatchService;
import com.ronald.crm.webhook.service.WebhookService;
import com.ronald.crm.webhook.service.WebhookSubscriber;
import com.ronald.crm.webhook.web.dto.InstanceHistoryPayload;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Deletes a deleted schema's own webhooks in the same transaction, so that they can't come back to life
 * if a schema with the same name is created later. They must still hear about the instances deleted with
 * the schema, so the subscribers to those events are looked up before their webhooks are gone.
 */
@Component
@RequiredArgsConstructor
public class SchemaDeletionListener {

    private final WebhookService webhookService;
    private final WebhookDispatchService dispatchService;
    private final ApplicationEventPublisher eventPublisher;
    private final CacheManager cacheManager;

    /** Deliveries to make once the schema delete has committed, to subscribers whose webhook may be gone by then. */
    record PendingDeliveries(List<WebhookSubscriber> subscribers, List<InstanceHistoryPayload> payloads) {
    }

    /** Published before {@link SchemaDeletedEvent}, so the webhooks still exist here. */
    @EventListener
    public void onInstancesDeleted(SchemaInstancesDeletedEvent event) {
        List<WebhookSubscriber> subscribers =
                webhookService.findSubscribers(WebhookEventType.INSTANCE_DELETED, event.schemaInternalName());
        if (!subscribers.isEmpty()) {
            eventPublisher.publishEvent(new PendingDeliveries(subscribers,
                    event.deletions().stream().map(WebhookEventListener::deletedPayload).toList()));
        }
    }

    @EventListener
    public void onSchemaDeleted(SchemaDeletedEvent event) {
        webhookService.deleteForSchema(event.schemaInternalName());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void deliverAfterCommit(PendingDeliveries pending) {
        dispatchService.dispatchAll(WebhookEventType.INSTANCE_DELETED, pending.subscribers(), pending.payloads());
    }

    /** Not before the commit: until then, another write could put the deleted webhooks back in the cache. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void evictSubscribersAfterCommit(SchemaDeletedEvent event) {
        Cache cache = cacheManager.getCache(CacheNames.WEBHOOK_SUBSCRIBERS);
        if (cache != null) {
            cache.clear();
        }
    }
}
