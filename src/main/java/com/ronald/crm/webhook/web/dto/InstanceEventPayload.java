package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import java.time.Instant;

/** Body POSTed to subscribers of INSTANCE_CREATED, INSTANCE_UPDATED and INSTANCE_DELETED. */
public record InstanceEventPayload(
        WebhookEventType eventType,
        String schemaInternalName,
        Long instanceId,
        Instant occurredAt) {
}
