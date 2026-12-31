package com.ronald.crm.webhook.listener;

import com.ronald.crm.instance.event.InstanceCreatedEvent;
import com.ronald.crm.instance.event.InstanceDeletedEvent;
import com.ronald.crm.instance.event.InstancePropertyValueChangedEvent;
import com.ronald.crm.instance.event.InstanceUpdatedEvent;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.service.WebhookDeliveriesQueuedEvent;
import com.ronald.crm.webhook.service.WebhookDeliveryQueue;
import com.ronald.crm.webhook.service.WebhookDeliveryWorker;
import com.ronald.crm.webhook.web.dto.InstanceEventPayload;
import com.ronald.crm.webhook.web.dto.PropertyValueChangedPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Bridges instance-layer domain events (which know nothing about webhooks) to webhook delivery.
 * Deliveries are stored {@link TransactionPhase#BEFORE_COMMIT}, inside the write's own transaction, so a
 * write and its deliveries are committed or rolled back together; they are sent only once that
 * transaction has committed.
 */
@Component
@RequiredArgsConstructor
public class WebhookEventListener {

    private final WebhookDeliveryQueue deliveryQueue;
    private final WebhookDeliveryWorker deliveryWorker;

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onInstanceCreated(InstanceCreatedEvent event) {
        deliveryQueue.enqueue(WebhookEventType.INSTANCE_CREATED, event.schemaInternalName(), new InstanceEventPayload(
                WebhookEventType.INSTANCE_CREATED, event.schemaInternalName(), event.instanceId(), event.occurredAt()));
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onInstanceUpdated(InstanceUpdatedEvent event) {
        deliveryQueue.enqueue(WebhookEventType.INSTANCE_UPDATED, event.schemaInternalName(), new InstanceEventPayload(
                WebhookEventType.INSTANCE_UPDATED, event.schemaInternalName(), event.instanceId(), event.occurredAt()));
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onInstanceDeleted(InstanceDeletedEvent event) {
        deliveryQueue.enqueue(WebhookEventType.INSTANCE_DELETED, event.schemaInternalName(), new InstanceEventPayload(
                WebhookEventType.INSTANCE_DELETED, event.schemaInternalName(), event.instanceId(), event.occurredAt()));
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onPropertyValueChanged(InstancePropertyValueChangedEvent event) {
        deliveryQueue.enqueue(WebhookEventType.PROPERTY_VALUE_CHANGED, event.schemaInternalName(), new PropertyValueChangedPayload(
                WebhookEventType.PROPERTY_VALUE_CHANGED, event.schemaInternalName(), event.instanceId(),
                event.propertyInternalName(), event.oldValue(), event.newValue(), event.occurredAt()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDeliveriesQueued(WebhookDeliveriesQueuedEvent event) {
        deliveryWorker.submit(event.deliveryIds());
    }
}
