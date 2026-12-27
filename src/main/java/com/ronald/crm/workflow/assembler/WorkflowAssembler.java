package com.ronald.crm.workflow.assembler;

import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.workflow.domain.WorkflowAction;
import com.ronald.crm.workflow.domain.WorkflowCondition;
import com.ronald.crm.workflow.domain.WorkflowDefinition;
import com.ronald.crm.workflow.service.WorkflowActionParamsCodec;
import com.ronald.crm.workflow.validator.WorkflowValidator.Resolved;
import com.ronald.crm.workflow.web.dto.WorkflowActionResponse;
import com.ronald.crm.workflow.web.dto.WorkflowConditionResponse;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionResponse;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionUpdateRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class WorkflowAssembler {

    private final WorkflowActionParamsCodec actionParamsCodec;

    public WorkflowDefinition toEntity(SchemaDefinition schema, WorkflowDefinitionCreateRequest request, Resolved resolved) {
        WorkflowDefinition workflow = new WorkflowDefinition();
        workflow.setSchemaInternalName(schema.getInternalName());
        workflow.setName(request.name());
        workflow.setTriggerEventType(request.triggerEventType());
        workflow.setTriggerPropertyInternalName(request.triggerPropertyInternalName());
        workflow.setActive(request.active() == null || request.active());
        replaceConditions(workflow, resolved.conditions());
        replaceActions(workflow, resolved.actions());
        return workflow;
    }

    public void updateEntity(WorkflowDefinition workflow, WorkflowDefinitionUpdateRequest request, Resolved resolved) {
        workflow.setName(request.name());
        workflow.setActive(request.active());
        replaceConditions(workflow, resolved.conditions());
        replaceActions(workflow, resolved.actions());
    }

    public WorkflowDefinitionResponse toResponse(WorkflowDefinition workflow) {
        return new WorkflowDefinitionResponse(
                workflow.getId(),
                workflow.getSchemaInternalName(),
                workflow.getName(),
                workflow.getTriggerEventType(),
                workflow.getTriggerPropertyInternalName(),
                workflow.isActive(),
                workflow.getConditions().stream().map(this::toConditionResponse).toList(),
                workflow.getActions().stream().map(this::toActionResponse).toList(),
                workflow.getCreatedDate(),
                workflow.getLastUpdatedDate(),
                workflow.getVersion());
    }

    // clear() + addAll(), not a new list reference: workflow's conditions/actions are
    // cascade=ALL/orphanRemoval=true collections that may already be managed by Hibernate.
    private void replaceConditions(WorkflowDefinition workflow, Iterable<WorkflowCondition> conditions) {
        workflow.getConditions().clear();
        for (WorkflowCondition condition : conditions) {
            condition.setWorkflowDefinition(workflow);
            workflow.getConditions().add(condition);
        }
    }

    private void replaceActions(WorkflowDefinition workflow, Iterable<WorkflowAction> actions) {
        workflow.getActions().clear();
        for (WorkflowAction action : actions) {
            action.setWorkflowDefinition(workflow);
            workflow.getActions().add(action);
        }
    }

    private WorkflowConditionResponse toConditionResponse(WorkflowCondition condition) {
        return new WorkflowConditionResponse(condition.getPropertyInternalName(), condition.getOperator(), condition.getComparisonValue());
    }

    private WorkflowActionResponse toActionResponse(WorkflowAction action) {
        return new WorkflowActionResponse(
                action.getSequenceIndex(), action.getActionType(), action.getTargetPropertyInternalName(), action.getValue(),
                action.getHandlerKey(), actionParamsCodec.decode(action.getActionParams()));
    }
}
