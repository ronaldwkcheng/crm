package com.ronald.crm.workflow.listener;

import com.ronald.crm.instance.domain.InstancePropertyValue;
import com.ronald.crm.instance.event.InstanceCreatedEvent;
import com.ronald.crm.instance.event.InstanceDeletedEvent;
import com.ronald.crm.instance.event.InstancePropertyValueChangedEvent;
import com.ronald.crm.instance.event.InstanceUpdatedEvent;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Bridges instance-layer domain events to workflow execution: for each active
 * {@link WorkflowDefinition} whose trigger matches the event (and, for
 * {@code PROPERTY_VALUE_CHANGED}, whose {@code triggerPropertyInternalName} matches the property that
 * actually changed) and whose conditions all match the instance's current state, runs its actions via
 * {@link WorkflowActionExecutor}.
 *
 * <p>Fires only {@link TransactionPhase#AFTER_COMMIT} (a rolled-back write never triggers a workflow
 * for data that was never actually persisted), in its own {@code REQUIRES_NEW} transaction -- same
 * post-commit pattern as {@code CalculatedPropertyRecomputeListener} -- but deliberately NOT
 * {@code @Async}: Phase 1 workflows are synchronous and immediate, so their effects are visible before
 * the original API call returns.
 *
 * <p>Phase 1 is single-level: {@link #MAX_WORKFLOW_DEPTH} hard-stops any event whose
 * {@code workflowDepth} is already at the cap, so a workflow action's own resulting instance event
 * never triggers another workflow (including itself). Phase 2 replaces this fixed constant with a
 * configurable chain depth plus cycle detection.
 *
 * <p>Every matched workflow's conditions are evaluated against one property-value snapshot taken once
 * per triggering event, not re-read after each workflow runs -- so which workflows fire, and against
 * what state, never depends on the order several matched workflows happen to run in.
 *
 * <p>One workflow failing (any exception from {@link WorkflowActionExecutor#execute}) is logged and
 * skipped, like {@code WebhookDispatchService}/{@code CalculatedPropertyRecomputeListener}'s
 * best-effort-per-item precedent: it must not stop any other workflow matched by the same event.
 */
@Component
@RequiredArgsConstructor
public class WorkflowEventListener {

    private static final Logger log = LoggerFactory.getLogger(WorkflowEventListener.class);
    private static final int MAX_WORKFLOW_DEPTH = 1;

    private final WorkflowDefinitionRepository workflowDefinitionRepository;
    private final SchemaDefinitionService schemaDefinitionService;
    private final SchemaInstanceRepository schemaInstanceRepository;
    private final InstancePropertyValueRepository instancePropertyValueRepository;
    private final WorkflowActionExecutor workflowActionExecutor;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onInstanceCreated(InstanceCreatedEvent event) {
        runMatching(event.schemaInternalName(), event.instanceId(), WorkflowTriggerType.INSTANCE_CREATED, null, event.workflowDepth());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onInstanceUpdated(InstanceUpdatedEvent event) {
        runMatching(event.schemaInternalName(), event.instanceId(), WorkflowTriggerType.INSTANCE_UPDATED, null, event.workflowDepth());
    }

    // INSTANCE_DELETED is matched (so it's visible/listable as a trigger type) but never acted on in
    // Phase 1: the instance row is already gone by AFTER_COMMIT, so there is no live property snapshot
    // to evaluate conditions against, and WorkflowValidator already guarantees such a workflow has no
    // UPDATE_PROPERTY action -- the only Phase 1 action type -- so there is nothing to run yet (a
    // future CUSTOM action, see the workflow engine plan's Phase 3, is the real use case).
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInstanceDeleted(InstanceDeletedEvent event) {
        // no-op for now
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPropertyValueChanged(InstancePropertyValueChangedEvent event) {
        runMatching(event.schemaInternalName(), event.instanceId(), WorkflowTriggerType.PROPERTY_VALUE_CHANGED,
                event.propertyInternalName(), event.workflowDepth());
    }

    private void runMatching(String schemaInternalName, Long instanceId, WorkflowTriggerType triggerType,
                              String changedPropertyInternalName, int workflowDepth) {
        if (workflowDepth >= MAX_WORKFLOW_DEPTH) {
            return;
        }
        List<WorkflowDefinition> candidates = workflowDefinitionRepository
                .findBySchemaInternalNameAndTriggerEventTypeAndActiveTrue(schemaInternalName, triggerType);
        List<WorkflowDefinition> matched = triggerType == WorkflowTriggerType.PROPERTY_VALUE_CHANGED
                ? candidates.stream().filter(w -> w.getTriggerPropertyInternalName().equals(changedPropertyInternalName)).toList()
                : candidates;
        if (matched.isEmpty()) {
            return;
        }

        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(schemaInternalName);
        Map<String, String> currentEncodedValues = loadCurrentPropertyValues(schema, instanceId);
        for (WorkflowDefinition workflow : matched) {
            try {
                if (matchesConditions(workflow, currentEncodedValues)) {
                    workflowActionExecutor.execute(schema, instanceId, workflow, workflowDepth + 1);
                }
            } catch (RuntimeException ex) {
                log.warn("Workflow execution failed: workflowId={}, name={}, schema={}, instanceId={}: {}",
                        workflow.getId(), workflow.getName(), schemaInternalName, instanceId, ex.getMessage());
            }
        }
    }

    private Map<String, String> loadCurrentPropertyValues(SchemaDefinition schema, Long instanceId) {
        return schemaInstanceRepository.findBySchemaDefinitionAndId(schema, instanceId)
                .map(instance -> instancePropertyValueRepository.findByInstance(instance).stream()
                        .collect(Collectors.toMap(v -> v.getProperty().getInternalName(), InstancePropertyValue::getValue)))
                .orElse(Map.of());
    }

    private boolean matchesConditions(WorkflowDefinition workflow, Map<String, String> currentEncodedValues) {
        for (WorkflowCondition condition : workflow.getConditions()) {
            if (!matches(condition, currentEncodedValues.get(condition.getPropertyInternalName()))) {
                return false;
            }
        }
        return true;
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
