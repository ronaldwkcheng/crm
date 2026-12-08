package com.ronald.crm.instance.event;

import java.time.Instant;

/** Published after an instance delete transaction commits; consumed by the webhook dispatcher. */
public record InstanceDeletedEvent(String schemaInternalName, Long instanceId, Instant occurredAt) {
}
