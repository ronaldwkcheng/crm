package com.ronald.crm.webhook.service;

import java.util.List;

/** Published when deliveries were stored, so they can be sent as soon as the storing transaction commits. */
public record WebhookDeliveriesQueuedEvent(List<Long> deliveryIds) {
}
