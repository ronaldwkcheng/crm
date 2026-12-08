package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import java.time.Instant;

/** Body POSTed to subscribers of PROPERTY_VALUE_CHANGED, one per property whose value actually changed. */
public record PropertyValueChangedPayload(
        WebhookEventType eventType,
        String schemaInternalName,
        Long instanceId,
        String propertyInternalName,
        Object oldValue,
        Object newValue,
        Instant occurredAt) {
}
