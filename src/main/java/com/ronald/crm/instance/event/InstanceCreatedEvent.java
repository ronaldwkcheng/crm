package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published after an instance create transaction commits; consumed by the webhook dispatcher and
 * {@code WorkflowEventListener}. {@code workflowDepth} is 0 for a direct API create and would be
 * incremented for one caused by a workflow action -- no Phase 1 action type creates an instance, so
 * it is always 0 for now; see {@code WorkflowEventListener}'s single-level recursion guard.
 */
public record InstanceCreatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt, int workflowDepth) {
}
