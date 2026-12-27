package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published after an instance delete transaction commits; consumed by the webhook dispatcher and
 * {@code WorkflowEventListener}. {@code workflowDepth} is 0 for a direct API delete -- no Phase 1
 * action type deletes an instance, so it is always 0 for now; see {@code WorkflowEventListener}'s
 * single-level recursion guard.
 */
public record InstanceDeletedEvent(String schemaInternalName, Long instanceId, Instant occurredAt, int workflowDepth) {
}
