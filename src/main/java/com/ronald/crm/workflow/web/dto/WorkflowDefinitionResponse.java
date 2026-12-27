package com.ronald.crm.workflow.web.dto;

import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import java.time.Instant;
import java.util.List;

public record WorkflowDefinitionResponse(
        Long id,
        String schemaInternalName,
        String name,
        WorkflowTriggerType triggerEventType,
        String triggerPropertyInternalName,
        boolean active,
        List<WorkflowConditionResponse> conditions,
        List<WorkflowActionResponse> actions,
        Instant createdDate,
        Instant lastUpdatedDate,
        Long version) {
}
