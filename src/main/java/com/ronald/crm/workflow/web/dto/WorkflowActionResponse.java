package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowActionType;

public record WorkflowActionResponse(
        int sequenceIndex,
        WorkflowActionType actionType,
        String targetPropertyInternalName,
        String value) {
}
