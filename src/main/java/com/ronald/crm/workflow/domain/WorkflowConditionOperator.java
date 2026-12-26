package com.ronald.crm.workflow.domain;

/**
 * How a {@link WorkflowCondition} compares the triggering instance's current property value against
 * {@link WorkflowCondition#getComparisonValue()}. {@code comparisonValue} is required for
 * {@code EQUALS}/{@code NOT_EQUALS} and must be absent for {@code IS_NULL}/{@code IS_NOT_NULL};
 * enforced in {@code WorkflowValidator}, not the schema.
 */
public enum WorkflowConditionOperator {
    EQUALS,
    NOT_EQUALS,
    IS_NULL,
    IS_NOT_NULL
}
