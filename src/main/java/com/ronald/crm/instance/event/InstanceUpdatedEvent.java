package com.ronald.crm.instance.event;

import java.time.Instant;
import java.util.Map;

/**
 * Published by an instance update; consumed by the webhook dispatcher once its transaction commits.
 *
 * @param historicalProperties all the instance's property values from just before the update, decoded as
 *                             in an {@code InstanceResponse}
 */
public record InstanceUpdatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt,
                                   Map<String, Object> historicalProperties) {
}
