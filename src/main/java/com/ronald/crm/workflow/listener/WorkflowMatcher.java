package com.ronald.crm.workflow.listener;

import com.ronald.crm.instance.domain.InstancePropertyValue;
import com.ronald.crm.instance.event.InstanceDeletedEvent;
import com.ronald.crm.instance.repository.InstancePropertyValueRepository;
import com.ronald.crm.instance.repository.SchemaInstanceRepository;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import com.ronald.crm.workflow.domain.WorkflowCondition;
import com.ronald.crm.workflow.domain.WorkflowDefinition;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.repository.WorkflowDefinitionRepository;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Finds the active workflows whose trigger matches an instance event and whose conditions all match
 * the instance's state.
 *
 * <p>Every candidate's conditions are evaluated against one property-value snapshot taken once per
 * event, not re-read after each workflow runs -- so which workflows fire never depends on the order
 * they run in. For {@code INSTANCE_DELETED} the rows are already gone by {@code AFTER_COMMIT}, so the
 * snapshot is {@link InstanceDeletedEvent#propertyValuesAtDeletion()} instead of a live read.
 *
 * <p>Returns ids and names rather than entities because its transaction, and with it the database
 * connection, must be finished before any matched workflow runs (see {@code WorkflowEventListener}).
 */
@Component
@RequiredArgsConstructor
class WorkflowMatcher {

    private final WorkflowDefinitionRepository workflowDefinitionRepository;
    private final SchemaDefinitionService schemaDefinitionService;
    private final SchemaInstanceRepository schemaInstanceRepository;
    private final InstancePropertyValueRepository instancePropertyValueRepository;

    record MatchedWorkflow(Long id, String name) {
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<MatchedWorkflow> findMatching(WorkflowTrigger trigger) {
        List<WorkflowDefinition> candidates = workflowDefinitionRepository
                .findBySchemaInternalNameAndTriggerEventTypeAndActiveTrue(trigger.schemaInternalName(), trigger.type()).stream()
                .filter(w -> trigger.type() != WorkflowTriggerType.PROPERTY_VALUE_CHANGED
                        || w.getTriggerPropertyInternalName().equals(trigger.changedPropertyInternalName()))
                .toList();
        if (candidates.isEmpty()) {
            return List.of();
        }
        Map<String, String> encodedValues = trigger.type() == WorkflowTriggerType.INSTANCE_DELETED
                ? trigger.propertyValuesAtDeletion()
                : loadCurrentPropertyValues(trigger.schemaInternalName(), trigger.instanceId());
        return candidates.stream()
                .filter(w -> matchesConditions(w, encodedValues))
                .map(w -> new MatchedWorkflow(w.getId(), w.getName()))
                .toList();
    }

    private Map<String, String> loadCurrentPropertyValues(String schemaInternalName, Long instanceId) {
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        return schemaInstanceRepository.findBySchemaDefinitionAndId(schema, instanceId)
                .map(instance -> instancePropertyValueRepository.findByInstance(instance).stream()
                        .collect(Collectors.toMap(v -> v.getProperty().getInternalName(), InstancePropertyValue::getValue)))
                .orElse(Map.of());
    }

    private boolean matchesConditions(WorkflowDefinition workflow, Map<String, String> encodedValues) {
        return workflow.getConditions().stream()
                .allMatch(condition -> matches(condition, encodedValues.get(condition.getPropertyInternalName())));
    }

    private boolean matches(WorkflowCondition condition, String currentEncoded) {
        return switch (condition.getOperator()) {
            case EQUALS -> Objects.equals(currentEncoded, condition.getComparisonValue());
            case NOT_EQUALS -> !Objects.equals(currentEncoded, condition.getComparisonValue());
            case CONTAINS -> currentEncoded != null && Arrays.asList(currentEncoded.split(",")).contains(condition.getComparisonValue());
            case NOT_CONTAINS -> currentEncoded == null || !Arrays.asList(currentEncoded.split(",")).contains(condition.getComparisonValue());
            case IS_NULL -> currentEncoded == null;
            case IS_NOT_NULL -> currentEncoded != null;
        };
    }
}
