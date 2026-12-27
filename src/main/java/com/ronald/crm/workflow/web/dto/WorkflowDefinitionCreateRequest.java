package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * {@code triggerPropertyInternalName} is required iff {@code triggerEventType == PROPERTY_VALUE_CHANGED};
 * see {@code WorkflowValidator}. {@code active} defaults to {@code true} when omitted.
 */
public record WorkflowDefinitionCreateRequest(
        @NotBlank String schemaInternalName,
        @NotBlank String name,
        @NotNull WorkflowTriggerType triggerEventType,
        String triggerPropertyInternalName,
        Boolean active,
        @NotNull List<@Valid WorkflowConditionRequest> conditions,
        @NotNull List<@Valid WorkflowActionRequest> actions) {
}
