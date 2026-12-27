package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowActionType;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/**
 * {@code targetPropertyInternalName} and {@code value} are required for {@code UPDATE_PROPERTY}; see
 * {@code WorkflowValidator}. For a {@code SELECT_MULTIPLE} target property, {@code value} is the
 * selections joined with a comma, same convention as {@code InstancePropertyValue#getValue()}.
 *
 * <p>{@code handlerKey} is required for {@code CUSTOM}; {@code actionParams} is optional freeform
 * parameters for that handler.
 */
public record WorkflowActionRequest(
        @NotNull Integer sequenceIndex,
        @NotNull WorkflowActionType actionType,
        String targetPropertyInternalName,
        String value,
        String handlerKey,
        Map<String, String> actionParams) {

    /** Convenience for an {@code UPDATE_PROPERTY} action, which never has a {@code handlerKey}/{@code actionParams}. */
    public WorkflowActionRequest(Integer sequenceIndex, WorkflowActionType actionType, String targetPropertyInternalName, String value) {
        this(sequenceIndex, actionType, targetPropertyInternalName, value, null, null);
    }
}
