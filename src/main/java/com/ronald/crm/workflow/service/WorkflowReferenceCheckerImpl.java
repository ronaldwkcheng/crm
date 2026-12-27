package com.ronald.crm.workflow.service;

import com.ronald.crm.metadata.service.WorkflowReferenceChecker;
import com.ronald.crm.workflow.repository.WorkflowActionRepository;
import com.ronald.crm.workflow.repository.WorkflowConditionRepository;
import com.ronald.crm.workflow.repository.WorkflowDefinitionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class WorkflowReferenceCheckerImpl implements WorkflowReferenceChecker {

    private final WorkflowDefinitionRepository workflowDefinitionRepository;
    private final WorkflowConditionRepository workflowConditionRepository;
    private final WorkflowActionRepository workflowActionRepository;

    @Override
    public boolean isReferencedByAWorkflow(String schemaInternalName, String propertyInternalName) {
        return workflowDefinitionRepository.existsBySchemaInternalNameAndTriggerPropertyInternalName(schemaInternalName, propertyInternalName)
                || workflowConditionRepository.existsByWorkflowDefinition_SchemaInternalNameAndPropertyInternalName(
                        schemaInternalName, propertyInternalName)
                || workflowActionRepository.existsByWorkflowDefinition_SchemaInternalNameAndTargetPropertyInternalName(
                        schemaInternalName, propertyInternalName);
    }
}
