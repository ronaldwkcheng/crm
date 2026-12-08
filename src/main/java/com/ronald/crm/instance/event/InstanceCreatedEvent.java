package com.ronald.crm.instance.event;

import java.time.Instant;

/** Published after an instance create transaction commits; consumed by the webhook dispatcher. */
public record InstanceCreatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt) {
}
