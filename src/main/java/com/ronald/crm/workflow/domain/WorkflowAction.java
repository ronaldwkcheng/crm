package com.ronald.crm.workflow.domain;

import com.ronald.crm.common.domain.BaseAuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * One step of a {@link WorkflowDefinition}'s ordered action sequence ({@link #sequenceIndex}, run
 * low to high). {@code UPDATE_PROPERTY} is the only {@link WorkflowActionType} in Phase 1: it sets
 * {@link #targetPropertyInternalName} on the triggering instance to {@link #value} (a canonical
 * encoded string, same convention as {@code InstancePropertyValue#getValue()}).
 */
@Getter
@Setter
@Entity
@Table(name = "workflow_action")
public class WorkflowAction extends BaseAuditableEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "workflow_definition_id", nullable = false, updatable = false)
    private WorkflowDefinition workflowDefinition;

    @Column(name = "sequence_index", nullable = false, updatable = false)
    private int sequenceIndex;

    @Enumerated(EnumType.STRING)
    @Column(name = "action_type", nullable = false, updatable = false)
    private WorkflowActionType actionType;

    /** Required iff {@code actionType == UPDATE_PROPERTY}; enforced in WorkflowValidator. */
    @Column(name = "target_property_internal_name", updatable = false)
    private String targetPropertyInternalName;

    // Named action_value, not value: VALUE is a reserved word in H2 (and several other SQL dialects),
    // same reason InstancePropertyValue's column is property_value, not value.
    /** Required iff {@code actionType == UPDATE_PROPERTY}; enforced in WorkflowValidator. */
    @Column(name = "action_value", length = 4000)
    private String value;
}
