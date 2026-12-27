package com.ronald.crm.instance.event;

import java.time.Instant;
import java.util.List;

/**
 * Published after an instance delete transaction commits; consumed by the webhook dispatcher and
 * {@code WorkflowEventListener}. {@code workflowChain} is the ordered ids of every
 * {@code WorkflowDefinition} whose action led, directly or transitively, to this event -- empty for a
 * direct API delete. No Phase 1/2 action type deletes an instance, so it is always empty for now; see
 * {@code WorkflowEventListener}'s chain-depth and cycle guards.
 */
public record InstanceDeletedEvent(String schemaInternalName, Long instanceId, Instant occurredAt, List<Long> workflowChain) {
}
