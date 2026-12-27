package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowConditionOperator;

public record WorkflowConditionResponse(
        String propertyInternalName,
        WorkflowConditionOperator operator,
        String comparisonValue) {
}
