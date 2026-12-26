package com.ronald.crm.workflow.domain;

import com.ronald.crm.common.domain.BaseAuditableEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * A workflow: when an instance of {@link #schemaInternalName} fires {@link #triggerEventType} (and,
 * for {@code PROPERTY_VALUE_CHANGED}, the change is to {@link #triggerPropertyInternalName}), and
 * every {@link #conditions} entry matches, {@link #actions} runs in {@code sequenceIndex} order
 * against the triggering instance. See {@code WorkflowEventListener} (Phase 1 PR 3) for execution.
 */
@Getter
@Setter
@Entity
@Table(name = "workflow_definition")
public class WorkflowDefinition extends BaseAuditableEntity {

    @Column(name = "schema_internal_name", nullable = false, updatable = false)
    private String schemaInternalName;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_event_type", nullable = false, updatable = false)
    private WorkflowTriggerType triggerEventType;

    /** Required iff {@code triggerEventType == PROPERTY_VALUE_CHANGED}; enforced in WorkflowValidator. */
    @Column(name = "trigger_property_internal_name", updatable = false)
    private String triggerPropertyInternalName;

    /** An inactive workflow is never matched by the listener, but stays editable and re-activatable. */
    @Column(nullable = false)
    private boolean active = true;

    @OneToMany(mappedBy = "workflowDefinition", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<WorkflowCondition> conditions = new ArrayList<>();

    @OneToMany(mappedBy = "workflowDefinition", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sequenceIndex asc")
    private List<WorkflowAction> actions = new ArrayList<>();
}
