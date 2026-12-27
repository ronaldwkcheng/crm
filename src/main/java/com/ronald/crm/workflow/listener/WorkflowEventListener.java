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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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
 * {@code @Async}: workflows are synchronous and immediate, so their effects are visible before the
 * original API call returns.
 *
 * <p>Phase 2 ("workflow-triggers-workflow"): an event's {@code workflowChain} is the ordered ids of
 * every workflow whose action led, directly or transitively, to it. {@link #maxChainDepth}
 * (configurable via {@code crm.workflow.max-chain-depth}, Phase 1's hardcoded single-level cap of 1
 * was this same guard, just not yet configurable) hard-stops a chain once it reaches that many hops,
 * so a workflow's own resulting instance events don't cascade forever. Cycle detection rejects a
 * workflow whose id is already in the incoming chain -- {@code A -> B -> A} -- even when still under
 * the depth cap, so a short cycle doesn't silently run until the cap happens to catch it; only that
 * one workflow is skipped, not the whole event (another matched workflow not part of the cycle still
 * runs). Both guards log the chain at {@code WARN} when they truncate it, {@code DEBUG} otherwise, so
 * a chain's full path is reconstructable from the logs.
 *
 * <p>Every matched workflow's conditions are evaluated against one property-value snapshot taken once
 * per triggering event, not re-read after each workflow runs -- so which workflows fire, and against
 * what state, never depends on the order several matched workflows happen to run in. For
 * {@code INSTANCE_DELETED} there is nothing left to read from the database by {@code AFTER_COMMIT} (the
 * instance row and its property values are already gone), so that snapshot is instead
 * {@link InstanceDeletedEvent#propertyValuesAtDeletion()}, captured by {@code InstanceService#delete}
 * immediately before it deleted them -- the deleted instance's last known state, not a live read.
 *
 * <p>One workflow failing (any exception from {@link WorkflowActionExecutor#execute}) is logged and
 * skipped, like {@code WebhookDispatchService}/{@code CalculatedPropertyRecomputeListener}'s
 * best-effort-per-item precedent: it must not stop any other workflow matched by the same event.
 * {@code execute} runs in its own {@code REQUIRES_NEW} transaction (see its Javadoc) precisely so a
 * failure there cannot mark *this* method's own transaction rollback-only and silently roll back a
 * sibling workflow's otherwise-successful work underneath this {@code catch}.
 */
@Component
@RequiredArgsConstructor
public class WorkflowEventListener {

    private static final Logger log = LoggerFactory.getLogger(WorkflowEventListener.class);

    @Value("${crm.workflow.max-chain-depth:5}")
    private int maxChainDepth;

    private final WorkflowDefinitionRepository workflowDefinitionRepository;
    private final SchemaDefinitionService schemaDefinitionService;
    private final SchemaInstanceRepository schemaInstanceRepository;
    private final InstancePropertyValueRepository instancePropertyValueRepository;
    private final WorkflowActionExecutor workflowActionExecutor;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onInstanceCreated(InstanceCreatedEvent event) {
        runMatching(event.schemaInternalName(), event.instanceId(), WorkflowTriggerType.INSTANCE_CREATED, null, event.workflowChain(), null);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onInstanceUpdated(InstanceUpdatedEvent event) {
        runMatching(event.schemaInternalName(), event.instanceId(), WorkflowTriggerType.INSTANCE_UPDATED, null, event.workflowChain(), null);
    }

    // WorkflowValidator still permanently rejects UPDATE_PROPERTY for an INSTANCE_DELETED-triggered
    // workflow (nothing left to write once the instance is gone); CUSTOM is the only action type that
    // can run here, using propertyValuesAtDeletion in place of a live read.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onInstanceDeleted(InstanceDeletedEvent event) {
        runMatching(event.schemaInternalName(), event.instanceId(), WorkflowTriggerType.INSTANCE_DELETED, null,
                event.workflowChain(), event.propertyValuesAtDeletion());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onPropertyValueChanged(InstancePropertyValueChangedEvent event) {
        runMatching(event.schemaInternalName(), event.instanceId(), WorkflowTriggerType.PROPERTY_VALUE_CHANGED,
                event.propertyInternalName(), event.workflowChain(), null);
    }

    private void runMatching(String schemaInternalName, Long instanceId, WorkflowTriggerType triggerType,
                              String changedPropertyInternalName, List<Long> incomingChain,
                              Map<String, String> propertyValuesAtDeletion) {
        if (incomingChain.size() >= maxChainDepth) {
            log.warn("Workflow chain truncated by max-chain-depth ({}): schema={}, instanceId={}, chain={}",
                    maxChainDepth, schemaInternalName, instanceId, incomingChain);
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
        Map<String, String> currentEncodedValues = triggerType == WorkflowTriggerType.INSTANCE_DELETED
                ? propertyValuesAtDeletion
                : loadCurrentPropertyValues(schema, instanceId);
        for (WorkflowDefinition workflow : matched) {
            if (incomingChain.contains(workflow.getId())) {
                log.warn("Workflow chain truncated by cycle detection: workflowId={}, name={}, schema={}, instanceId={}, chain={}",
                        workflow.getId(), workflow.getName(), schemaInternalName, instanceId, incomingChain);
                continue;
            }
            try {
                if (matchesConditions(workflow, currentEncodedValues)) {
                    List<Long> resultingChain = new ArrayList<>(incomingChain);
                    resultingChain.add(workflow.getId());
                    log.debug("Workflow hop running: workflowId={}, name={}, schema={}, instanceId={}, chain={}",
                            workflow.getId(), workflow.getName(), schemaInternalName, instanceId, resultingChain);
                    workflowActionExecutor.execute(schema, instanceId, workflow, List.copyOf(resultingChain), propertyValuesAtDeletion);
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
