package com.ronald.crm.workflow.domain;

/**
 * What a {@link WorkflowAction} does when it runs. {@code UPDATE_PROPERTY} is the only action type in
 * Phase 1; this is a discriminated column precisely so later action types (e.g. a Phase 3
 * {@code CUSTOM} action invoking a registered handler bean) are additive, with no migration churn.
 */
public enum WorkflowActionType {
    UPDATE_PROPERTY
}
