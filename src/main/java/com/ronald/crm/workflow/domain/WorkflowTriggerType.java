package com.ronald.crm.workflow.domain;

/**
 * The instance-data event a {@link WorkflowDefinition} fires on, same set as
 * {@code WebhookEventType}.
 *
 * <p>For {@code INSTANCE_DELETED}, the instance is already gone by the time
 * {@code WorkflowEventListener} runs ({@code AFTER_COMMIT}), so {@link WorkflowCondition} evaluation
 * can only use whatever the triggering event itself carries (schema, instance id, occurred-at) rather
 * than a live property lookup, and an {@code UPDATE_PROPERTY} {@link WorkflowAction} has nothing left
 * to write to -- {@code WorkflowValidator} rejects an {@code UPDATE_PROPERTY} action on an
 * {@code INSTANCE_DELETED}-triggered workflow for that reason. A {@code CUSTOM} action (see the
 * workflow engine plan's Phase 3) is the action type an {@code INSTANCE_DELETED} workflow actually
 * uses, e.g. to clean up unrelated state.
 */
public enum WorkflowTriggerType {
    INSTANCE_CREATED,
    INSTANCE_UPDATED,
    INSTANCE_DELETED,
    PROPERTY_VALUE_CHANGED
}
