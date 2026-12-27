package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowActionType;
import jakarta.validation.constraints.NotNull;

/**
 * {@code targetPropertyInternalName} and {@code value} are required for {@code UPDATE_PROPERTY}; see
 * {@code WorkflowValidator}. For a {@code SELECT_MULTIPLE} target property, {@code value} is the
 * selections joined with a comma, same convention as {@code InstancePropertyValue#getValue()}.
 */
public record WorkflowActionRequest(
        @NotNull Integer sequenceIndex,
        @NotNull WorkflowActionType actionType,
        String targetPropertyInternalName,
        String value) {
}
