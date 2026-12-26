package com.ronald.crm.workflow.repository;

import com.ronald.crm.workflow.domain.WorkflowDefinition;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkflowDefinitionRepository extends JpaRepository<WorkflowDefinition, Long> {

    Page<WorkflowDefinition> findBySchemaInternalName(String schemaInternalName, Pageable pageable);

    // Backs WorkflowEventListener (Phase 1 PR 3), the per-event lookup of every active workflow that
    // might fire for one schema+trigger combination.
    List<WorkflowDefinition> findBySchemaInternalNameAndTriggerEventTypeAndActiveTrue(
            String schemaInternalName, WorkflowTriggerType triggerEventType);
}
