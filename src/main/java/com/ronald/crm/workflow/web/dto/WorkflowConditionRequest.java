package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowConditionOperator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * {@code comparisonValue} is required for {@code EQUALS}/{@code NOT_EQUALS}/{@code CONTAINS}/
 * {@code NOT_CONTAINS} and must be absent for {@code IS_NULL}/{@code IS_NOT_NULL}; see
 * {@code WorkflowValidator}.
 */
public record WorkflowConditionRequest(
        @NotBlank String propertyInternalName,
        @NotNull WorkflowConditionOperator operator,
        String comparisonValue) {
}
