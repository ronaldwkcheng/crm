package com.ronald.crm.instance.event;

import java.time.Instant;

/** Published after an instance update transaction commits; consumed by the webhook dispatcher. */
public record InstanceUpdatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt) {
}
