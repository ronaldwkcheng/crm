package com.ronald.crm.webhook.listener;

import com.ronald.crm.instance.event.InstanceCreatedEvent;
import com.ronald.crm.instance.event.InstanceDeletedEvent;
import com.ronald.crm.instance.event.InstancePropertyValueChangedEvent;
import com.ronald.crm.instance.event.InstanceUpdatedEvent;
import com.ronald.crm.instance.event.SchemaInstancesDeletedEvent;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.service.WebhookDispatchService;
import com.ronald.crm.webhook.web.dto.InstanceEventPayload;
import com.ronald.crm.webhook.web.dto.InstanceHistoryPayload;
import com.ronald.crm.webhook.web.dto.PropertyValueChangedPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Bridges instance-layer domain events (which know nothing about webhooks) to webhook dispatch.
 * Each listener fires only {@link TransactionPhase#AFTER_COMMIT}, so a create/update/delete that
 * rolls back never triggers a webhook for data that was never actually persisted.
 */
@Component
@RequiredArgsConstructor
public class WebhookEventListener {

    private final WebhookDispatchService dispatchService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInstanceCreated(InstanceCreatedEvent event) {
        dispatchService.dispatch(WebhookEventType.INSTANCE_CREATED, event.schemaInternalName(), new InstanceEventPayload(
                WebhookEventType.INSTANCE_CREATED, event.schemaInternalName(), event.instanceId(), event.occurredAt()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInstanceUpdated(InstanceUpdatedEvent event) {
        dispatchService.dispatch(WebhookEventType.INSTANCE_UPDATED, event.schemaInternalName(), new InstanceHistoryPayload(
                WebhookEventType.INSTANCE_UPDATED, event.schemaInternalName(), event.instanceId(), event.historicalProperties(), event.occurredAt()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInstanceDeleted(InstanceDeletedEvent event) {
        dispatchService.dispatch(WebhookEventType.INSTANCE_DELETED, event.schemaInternalName(), deletedPayload(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSchemaInstancesDeleted(SchemaInstancesDeletedEvent event) {
        dispatchService.dispatchAll(WebhookEventType.INSTANCE_DELETED, event.schemaInternalName(),
                event.deletions().stream().map(WebhookEventListener::deletedPayload).toList());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPropertyValueChanged(InstancePropertyValueChangedEvent event) {
        dispatchService.dispatch(WebhookEventType.PROPERTY_VALUE_CHANGED, event.schemaInternalName(), new PropertyValueChangedPayload(
                WebhookEventType.PROPERTY_VALUE_CHANGED, event.schemaInternalName(), event.instanceId(),
                event.propertyInternalName(), event.oldValue(), event.newValue(), event.occurredAt()));
    }

    private static InstanceHistoryPayload deletedPayload(InstanceDeletedEvent event) {
        return new InstanceHistoryPayload(WebhookEventType.INSTANCE_DELETED, event.schemaInternalName(), event.instanceId(),
                event.historicalProperties(), event.occurredAt());
    }
}
