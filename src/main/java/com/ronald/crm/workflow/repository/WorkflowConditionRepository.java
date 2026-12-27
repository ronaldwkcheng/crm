package com.ronald.crm.workflow.repository;

import com.ronald.crm.workflow.domain.WorkflowCondition;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkflowConditionRepository extends JpaRepository<WorkflowCondition, Long> {

    // Backs WorkflowReferenceCheckerImpl's property-delete guard: whether any workflow's condition on
    // this schema still reads the property being deleted.
    boolean existsByWorkflowDefinition_SchemaInternalNameAndPropertyInternalName(String schemaInternalName, String propertyInternalName);
}
