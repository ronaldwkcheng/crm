package com.ronald.crm.webhook.domain;

/** The instance-data events a {@link Webhook} can subscribe to. */
public enum WebhookEventType {
    INSTANCE_CREATED,
    INSTANCE_UPDATED,
    INSTANCE_DELETED,
    PROPERTY_VALUE_CHANGED
}
