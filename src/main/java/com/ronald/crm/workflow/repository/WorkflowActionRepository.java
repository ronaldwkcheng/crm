package com.ronald.crm.workflow.repository;

import com.ronald.crm.workflow.domain.WorkflowAction;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkflowActionRepository extends JpaRepository<WorkflowAction, Long> {

    // Backs WorkflowReferenceCheckerImpl's property-delete guard: whether any workflow's
    // UPDATE_PROPERTY action on this schema still targets the property being deleted.
    boolean existsByWorkflowDefinition_SchemaInternalNameAndTargetPropertyInternalName(String schemaInternalName, String targetPropertyInternalName);
}
