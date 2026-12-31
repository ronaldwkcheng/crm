package com.ronald.crm.instance.event;

import java.util.List;

/**
 * Published when deleting a schema deletes all its instances; consumed by the webhook dispatcher once
 * the transaction commits. One event for all of them, rather than an {@link InstanceDeletedEvent} each,
 * so that a large schema can't overflow the dispatcher's queue.
 */
public record SchemaInstancesDeletedEvent(String schemaInternalName, List<InstanceDeletedEvent> deletions) {
}
