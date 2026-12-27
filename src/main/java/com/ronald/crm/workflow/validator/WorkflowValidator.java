package com.ronald.crm.workflow.validator;

import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.common.exception.ValidationException;
import com.ronald.crm.instance.service.PropertyValueCodec;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaDefinitionRepository;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.workflow.domain.WorkflowAction;
import com.ronald.crm.workflow.domain.WorkflowCondition;
import com.ronald.crm.workflow.domain.WorkflowDefinition;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.handler.WorkflowActionHandler;
import com.ronald.crm.workflow.service.WorkflowActionParamsCodec;
import com.ronald.crm.workflow.web.dto.WorkflowActionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowConditionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionUpdateRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Validates a workflow create/update request against its schema's live property metadata and, where
 * the shape allows it, canonicalizes {@code comparisonValue}/{@code value} through
 * {@link PropertyValueCodec} -- the same encoding {@code InstanceValidationService} applies to a
 * direct instance write -- so {@code WorkflowCondition}/{@code WorkflowAction} store values already in
 * the canonical form {@code InstancePropertyValue#getValue()} uses, and the later execution listener
 * (Phase 1 PR 3) can compare by plain string equality instead of re-parsing at match time.
 */
@Component
@RequiredArgsConstructor
public class WorkflowValidator {

    private final SchemaDefinitionRepository schemaDefinitionRepository;
    private final SchemaPropertyRepository schemaPropertyRepository;
    private final PropertyValueCodec propertyValueCodec;
    private final WorkflowActionParamsCodec actionParamsCodec;
    private final Map<String, WorkflowActionHandler> actionHandlers;

    public SchemaDefinition resolveSchema(String schemaInternalName) {
        return schemaDefinitionRepository.findByInternalName(schemaInternalName)
                .orElseThrow(() -> new NotFoundException("Schema not found: " + schemaInternalName));
    }

    /** Validates trigger + conditions + actions and returns the fully-built child entities. */
    public Resolved validateCreate(SchemaDefinition schema, WorkflowDefinitionCreateRequest request) {
        validateTrigger(schema, request.triggerEventType(), request.triggerPropertyInternalName());
        List<WorkflowCondition> conditions = resolveConditions(schema, request.conditions());
        List<WorkflowAction> actions = resolveActions(schema, request.triggerEventType(), request.actions());
        return new Resolved(conditions, actions);
    }

    public Resolved validateUpdate(SchemaDefinition schema, WorkflowDefinition existing, WorkflowDefinitionUpdateRequest request) {
        validateVersion(existing, request.version());
        List<WorkflowCondition> conditions = resolveConditions(schema, request.conditions());
        List<WorkflowAction> actions = resolveActions(schema, existing.getTriggerEventType(), request.actions());
        return new Resolved(conditions, actions);
    }

    public void validateVersion(WorkflowDefinition workflow, Long expectedVersion) {
        if (!workflow.getVersion().equals(expectedVersion)) {
            throw new ObjectOptimisticLockingFailureException(WorkflowDefinition.class, workflow.getId());
        }
    }

    private void validateTrigger(SchemaDefinition schema, WorkflowTriggerType triggerEventType, String triggerPropertyInternalName) {
        if (triggerEventType == WorkflowTriggerType.PROPERTY_VALUE_CHANGED) {
            if (triggerPropertyInternalName == null || triggerPropertyInternalName.isBlank()) {
                throw new ValidationException(
                        "triggerPropertyInternalName is required when triggerEventType is PROPERTY_VALUE_CHANGED");
            }
            SchemaProperty property = findProperty(schema, triggerPropertyInternalName);
            if (property.getPropertyType() == PropertyType.CALCULATED) {
                throw new ValidationException("triggerPropertyInternalName '" + triggerPropertyInternalName
                        + "' is CALCULATED: a recompute never fires PROPERTY_VALUE_CHANGED, so this trigger would never run");
            }
        } else if (triggerPropertyInternalName != null) {
            throw new ValidationException(
                    "triggerPropertyInternalName must be absent unless triggerEventType is PROPERTY_VALUE_CHANGED");
        }
    }

    private List<WorkflowCondition> resolveConditions(SchemaDefinition schema, List<WorkflowConditionRequest> requests) {
        List<String> errors = new ArrayList<>();
        List<WorkflowCondition> conditions = new ArrayList<>();
        for (WorkflowConditionRequest request : requests) {
            try {
                conditions.add(resolveCondition(schema, request));
            } catch (ValidationException ex) {
                errors.add(request.propertyInternalName() + ": " + ex.getMessage());
            }
        }
        if (!errors.isEmpty()) {
            throw new ValidationException("Workflow condition validation failed", errors);
        }
        return conditions;
    }

    private WorkflowCondition resolveCondition(SchemaDefinition schema, WorkflowConditionRequest request) {
        SchemaProperty property = findProperty(schema, request.propertyInternalName());
        boolean isMultiSelect = property.getPropertyType() == PropertyType.SELECT_MULTIPLE;
        String canonicalComparisonValue = switch (request.operator()) {
            case EQUALS, NOT_EQUALS -> {
                requireComparisonValue(request);
                if (isMultiSelect) {
                    throw new ValidationException(
                            request.operator() + " cannot be used on a SELECT_MULTIPLE property; use CONTAINS/NOT_CONTAINS");
                }
                yield propertyValueCodec.encode(property, request.comparisonValue());
            }
            case CONTAINS, NOT_CONTAINS -> {
                requireComparisonValue(request);
                if (!isMultiSelect) {
                    throw new ValidationException(request.operator() + " can only be used on a SELECT_MULTIPLE property");
                }
                yield validateEnumMember(property, request.comparisonValue());
            }
            case IS_NULL, IS_NOT_NULL -> {
                if (request.comparisonValue() != null) {
                    throw new ValidationException(request.operator() + " must not specify a comparisonValue");
                }
                yield null;
            }
        };
        // workflowDefinition is set by WorkflowAssembler once the parent entity exists.
        WorkflowCondition condition = new WorkflowCondition();
        condition.setPropertyInternalName(request.propertyInternalName());
        condition.setOperator(request.operator());
        condition.setComparisonValue(canonicalComparisonValue);
        return condition;
    }

    private List<WorkflowAction> resolveActions(SchemaDefinition schema, WorkflowTriggerType triggerEventType,
                                                 List<WorkflowActionRequest> requests) {
        List<String> errors = new ArrayList<>();
        List<WorkflowAction> actions = new ArrayList<>();
        Set<Integer> seenSequenceIndexes = new HashSet<>();
        for (WorkflowActionRequest request : requests) {
            if (!seenSequenceIndexes.add(request.sequenceIndex())) {
                errors.add("duplicate sequenceIndex: " + request.sequenceIndex());
                continue;
            }
            try {
                actions.add(resolveAction(schema, triggerEventType, request));
            } catch (ValidationException ex) {
                errors.add("sequenceIndex " + request.sequenceIndex() + ": " + ex.getMessage());
            }
        }
        if (!errors.isEmpty()) {
            throw new ValidationException("Workflow action validation failed", errors);
        }
        return actions;
    }

    private WorkflowAction resolveAction(SchemaDefinition schema, WorkflowTriggerType triggerEventType, WorkflowActionRequest request) {
        WorkflowAction action = new WorkflowAction();
        action.setSequenceIndex(request.sequenceIndex());
        action.setActionType(request.actionType());
        switch (request.actionType()) {
            case UPDATE_PROPERTY -> resolveUpdateProperty(schema, triggerEventType, request, action);
            case CUSTOM -> resolveCustom(triggerEventType, request, action);
        }
        return action;
    }

    private void resolveUpdateProperty(SchemaDefinition schema, WorkflowTriggerType triggerEventType,
                                        WorkflowActionRequest request, WorkflowAction action) {
        if (triggerEventType == WorkflowTriggerType.INSTANCE_DELETED) {
            throw new ValidationException("UPDATE_PROPERTY cannot be used on an INSTANCE_DELETED-triggered workflow: "
                    + "the instance is already gone by the time it runs");
        }
        if (request.targetPropertyInternalName() == null || request.targetPropertyInternalName().isBlank()) {
            throw new ValidationException("targetPropertyInternalName is required for UPDATE_PROPERTY");
        }
        if (request.value() == null) {
            throw new ValidationException("value is required for UPDATE_PROPERTY");
        }
        if (request.handlerKey() != null || request.actionParams() != null) {
            throw new ValidationException("handlerKey/actionParams must be absent for UPDATE_PROPERTY");
        }
        SchemaProperty target = findProperty(schema, request.targetPropertyInternalName());
        if (target.getPropertyType() == PropertyType.CALCULATED) {
            throw new ValidationException("targetPropertyInternalName '" + request.targetPropertyInternalName()
                    + "' is CALCULATED and cannot be written directly");
        }
        if (target.getVisibility() == PropertyVisibility.READ_ONLY || target.getVisibility() == PropertyVisibility.HIDDEN) {
            throw new ValidationException("targetPropertyInternalName '" + request.targetPropertyInternalName()
                    + "' is " + target.getVisibility() + " and cannot be written directly");
        }
        String canonicalValue = target.getPropertyType() == PropertyType.SELECT_MULTIPLE
                ? propertyValueCodec.encode(target, Arrays.asList(request.value().split(",")))
                : propertyValueCodec.encode(target, request.value());
        action.setTargetPropertyInternalName(request.targetPropertyInternalName());
        action.setValue(canonicalValue);
    }

    private void resolveCustom(WorkflowTriggerType triggerEventType, WorkflowActionRequest request, WorkflowAction action) {
        if (triggerEventType == WorkflowTriggerType.INSTANCE_DELETED) {
            throw new ValidationException("CUSTOM cannot be used on an INSTANCE_DELETED-triggered workflow yet: "
                    + "WorkflowEventListener does not execute any action for that trigger until a later PR");
        }
        if (request.handlerKey() == null || request.handlerKey().isBlank()) {
            throw new ValidationException("handlerKey is required for CUSTOM");
        }
        if (request.targetPropertyInternalName() != null || request.value() != null) {
            throw new ValidationException("targetPropertyInternalName/value must be absent for CUSTOM");
        }
        if (!actionHandlers.containsKey(request.handlerKey())) {
            throw new ValidationException(
                    "handlerKey '" + request.handlerKey() + "' does not match any registered WorkflowActionHandler bean");
        }
        action.setHandlerKey(request.handlerKey());
        action.setActionParams(actionParamsCodec.encode(request.actionParams()));
    }

    private String validateEnumMember(SchemaProperty property, String itemValue) {
        boolean found = property.getEnumTypeDefinition().getValues().stream()
                .anyMatch(value -> value.getItemValue().equals(itemValue));
        if (!found) {
            throw new ValidationException("'" + itemValue + "' is not a valid value of enum type '"
                    + property.getEnumTypeDefinition().getInternalName() + "'");
        }
        return itemValue;
    }

    private void requireComparisonValue(WorkflowConditionRequest request) {
        if (request.comparisonValue() == null) {
            throw new ValidationException(request.operator() + " requires a comparisonValue");
        }
    }

    private SchemaProperty findProperty(SchemaDefinition schema, String propertyInternalName) {
        return schemaPropertyRepository.findBySchemaDefinitionAndInternalName(schema, propertyInternalName)
                .orElseThrow(() -> new ValidationException(
                        "unknown property on schema '" + schema.getInternalName() + "': " + propertyInternalName));
    }

    /** The validated, canonical-encoded child entities a create/update is about to attach to its {@link WorkflowDefinition}. */
    public record Resolved(List<WorkflowCondition> conditions, List<WorkflowAction> actions) {
    }
}
