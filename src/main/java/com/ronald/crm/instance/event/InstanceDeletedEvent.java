package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published by an instance delete; consumed by the webhook dispatcher once its transaction commits.
 */
public record InstanceDeletedEvent(String schemaInternalName, Long instanceId, Instant occurredAt) {
}
