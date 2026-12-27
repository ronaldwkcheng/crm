package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowActionType;
import java.util.Map;

public record WorkflowActionResponse(
        int sequenceIndex,
        WorkflowActionType actionType,
        String targetPropertyInternalName,
        String value,
        String handlerKey,
        Map<String, String> actionParams) {
}
