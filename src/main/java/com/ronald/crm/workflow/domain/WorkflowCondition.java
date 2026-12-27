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
 * One AND-combined guard on a {@link WorkflowDefinition}: the triggering instance's current, decoded
 * value of {@link #propertyInternalName} must satisfy {@link #operator} (against
 * {@link #comparisonValue}, for the operators that take one) for the workflow's actions to run.
 */
@Getter
@Setter
@Entity
@Table(name = "workflow_condition")
public class WorkflowCondition extends BaseAuditableEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "workflow_definition_id", nullable = false, updatable = false)
    private WorkflowDefinition workflowDefinition;

    @Column(name = "property_internal_name", nullable = false, updatable = false)
    private String propertyInternalName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private WorkflowConditionOperator operator;

    /** Required iff {@code operator} is {@code EQUALS}/{@code NOT_EQUALS}; enforced in WorkflowValidator. */
    @Column(name = "comparison_value", length = 4000)
    private String comparisonValue;
}
