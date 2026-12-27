package com.ronald.crm.instance.event;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Published after an instance delete transaction commits; consumed by the webhook dispatcher and
 * {@code WorkflowEventListener}. {@code workflowChain} is the ordered ids of every
 * {@code WorkflowDefinition} whose action led, directly or transitively, to this event -- empty for a
 * direct API delete. No Phase 1/2 action type deletes an instance, so it is always empty for now; see
 * {@code WorkflowEventListener}'s chain-depth and cycle guards.
 *
 * @param propertyValuesAtDeletion the deleted instance's property values as they stood immediately
 *                                  before deletion, encoded the same way {@code InstancePropertyValue
 *                                  #getValue()} stores them -- captured because by {@code AFTER_COMMIT}
 *                                  the instance row and its property values are already gone, so this
 *                                  is the only state an {@code INSTANCE_DELETED}-triggered workflow's
 *                                  conditions/actions have left to read.
 */
public record InstanceDeletedEvent(String schemaInternalName, Long instanceId, Instant occurredAt, List<Long> workflowChain,
                                    Map<String, String> propertyValuesAtDeletion) {
}
