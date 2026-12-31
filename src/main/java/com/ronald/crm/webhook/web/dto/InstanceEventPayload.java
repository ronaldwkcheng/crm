package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import java.time.Instant;

/** Body POSTed to subscribers of INSTANCE_CREATED. */
public record InstanceEventPayload(
        WebhookEventType eventType,
        String schemaInternalName,
        Long instanceId,
        Instant occurredAt) {
}
