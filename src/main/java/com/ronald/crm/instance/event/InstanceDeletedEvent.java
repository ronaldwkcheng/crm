package com.ronald.crm.instance.event;

import java.time.Instant;
import java.util.Map;

/**
 * Published by an instance delete; consumed by the webhook dispatcher once its transaction commits.
 *
 * @param historicalProperties the instance's last property values, decoded as in an
 *                             {@code InstanceResponse}. Carried here because nobody can look them up
 *                             once the delete has committed.
 */
public record InstanceDeletedEvent(String schemaInternalName, Long instanceId, Instant occurredAt,
                                   Map<String, Object> historicalProperties) {
}
