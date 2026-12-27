package com.ronald.crm.instance.event;

import java.time.Instant;
import java.util.List;

/**
 * Published after an instance create transaction commits; consumed by the webhook dispatcher and
 * {@code WorkflowEventListener}. {@code workflowChain} is the ordered ids of every
 * {@code WorkflowDefinition} whose action led, directly or transitively, to this event -- empty for a
 * direct API create. No Phase 1/2 action type creates an instance, so it is always empty for now; see
 * {@code WorkflowEventListener}'s chain-depth and cycle guards.
 */
public record InstanceCreatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt, List<Long> workflowChain) {
}
