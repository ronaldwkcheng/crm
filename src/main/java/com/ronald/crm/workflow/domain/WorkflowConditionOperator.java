package com.ronald.crm.workflow.domain;

/**
 * How a {@link WorkflowCondition} compares the triggering instance's current property value against
 * {@link WorkflowCondition#getComparisonValue()}. {@code comparisonValue} is required for
 * {@code EQUALS}/{@code NOT_EQUALS}/{@code CONTAINS}/{@code NOT_CONTAINS} and must be absent for
 * {@code IS_NULL}/{@code IS_NOT_NULL}; enforced in {@code WorkflowValidator}, not the schema.
 *
 * <p>{@code CONTAINS}/{@code NOT_CONTAINS} are for a {@code SELECT_MULTIPLE} property: they test
 * whether {@code comparisonValue} is (or isn't) one of the property's current selections, consistent
 * with how {@code PropertyValueCodec} stores a {@code SELECT_MULTIPLE} value as its selections joined
 * with a comma. Using them against a non-{@code SELECT_MULTIPLE} property is rejected by
 * {@code WorkflowValidator}, the same way {@code EQUALS}/{@code NOT_EQUALS} are rejected against one.
 */
public enum WorkflowConditionOperator {
    EQUALS,
    NOT_EQUALS,
    CONTAINS,
    NOT_CONTAINS,
    IS_NULL,
    IS_NOT_NULL
}
