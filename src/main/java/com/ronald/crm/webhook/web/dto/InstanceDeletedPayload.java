package com.ronald.crm.webhook.web.dto;

import com.ronald.crm.webhook.domain.WebhookEventType;
import java.time.Instant;
import java.util.Map;

/**
 * Body POSTed to subscribers of INSTANCE_DELETED. Unlike the other instance events it carries the
 * instance's last property values, since a subscriber can no longer fetch them.
 */
public record InstanceDeletedPayload(
        WebhookEventType eventType,
        String schemaInternalName,
        Long instanceId,
        Map<String, Object> historicalProperties,
        Instant occurredAt) {
}
