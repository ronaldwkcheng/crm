package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published by an instance create; consumed by the webhook dispatcher once its transaction commits.
 */
public record InstanceCreatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt) {
}
