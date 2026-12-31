package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import java.time.Instant;
import java.util.Map;

/**
 * Body POSTed to subscribers of INSTANCE_UPDATED and INSTANCE_DELETED. {@code historicalProperties}
 * holds all the instance's property values from just before the update or delete, which a subscriber
 * can't fetch anymore.
 */
public record InstanceHistoryPayload(
        WebhookEventType eventType,
        String schemaInternalName,
        Long instanceId,
        Map<String, Object> historicalProperties,
        Instant occurredAt) {
}
