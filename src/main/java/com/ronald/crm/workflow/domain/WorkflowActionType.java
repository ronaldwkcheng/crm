package com.ronald.crm.workflow.domain;

/**
 * What a {@link WorkflowAction} does when it runs. This is a discriminated column precisely so action
 * types are additive, with no migration churn for the ones that follow.
 *
 * <ul>
 *   <li>{@code UPDATE_PROPERTY} -- sets a property on the triggering instance to a literal value.
 *   <li>{@code CUSTOM} -- invokes a registered {@code WorkflowActionHandler} Spring bean by
 *       {@link WorkflowAction#getHandlerKey()}, never arbitrary script execution: a handler is
 *       application code the dev team already wrote, compiled, reviewed and deployed, not something a
 *       workflow author supplies at save time. The handler-registry lookup/invocation itself lands in
 *       a later PR; for now this action type exists so {@code WorkflowValidator} can accept and store
 *       it.
 * </ul>
 */
public enum WorkflowActionType {
    UPDATE_PROPERTY,
    CUSTOM
}
