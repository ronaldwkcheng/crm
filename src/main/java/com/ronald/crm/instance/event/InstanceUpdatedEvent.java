package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published by an instance update; consumed by the webhook dispatcher once its transaction commits.
 */
public record InstanceUpdatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt) {
}
