package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published after an instance update transaction commits; consumed by the webhook dispatcher and
 * {@code WorkflowEventListener}. {@code workflowDepth} is 0 for a direct API update and 1 for one
 * caused by a {@code WorkflowAction}; see {@code WorkflowEventListener}'s single-level recursion guard.
 */
public record InstanceUpdatedEvent(String schemaInternalName, Long instanceId, Instant occurredAt, int workflowDepth) {
}
