package com.ronald.crm.workflow.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * {@code schemaInternalName}, {@code triggerEventType} and {@code triggerPropertyInternalName} are
 * immutable after creation: changing them would silently invalidate conditions/actions written
 * against the original schema. {@code conditions} and {@code actions} fully replace the workflow's
 * existing ones.
 */
public record WorkflowDefinitionUpdateRequest(
        @NotBlank String name,
        @NotNull Boolean active,
        @NotNull List<@Valid WorkflowConditionRequest> conditions,
        @NotNull List<@Valid WorkflowActionRequest> actions,
        @NotNull Long version) {
}
