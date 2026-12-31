package com.ronald.crm.workflow.listener;

import com.ronald.crm.instance.event.InstanceCreatedEvent;
import com.ronald.crm.instance.event.InstanceDeletedEvent;
import com.ronald.crm.instance.event.InstancePropertyValueChangedEvent;
import com.ronald.crm.instance.event.InstanceUpdatedEvent;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.listener.WorkflowMatcher.MatchedWorkflow;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Bridges instance-layer domain events to workflow execution: runs every workflow
 * {@link WorkflowMatcher} finds for an event via {@link WorkflowActionExecutor}.
 *
 * <p>Fires only {@link TransactionPhase#AFTER_COMMIT} (a rolled-back write never triggers a workflow
 * for data that was never actually persisted) but deliberately NOT {@code @Async}: workflows are
 * synchronous and immediate, so their effects are visible before the original API call returns.
 *
 * <p><b>Chains run in a loop, not nested.</b> A workflow's own writes raise further events, whose
 * listeners fire while that workflow's transaction is still completing -- and a transaction keeps its
 * database connection until its after-commit listeners return. Running the next workflow right there
 * would hold more connections with every hop, so a single long chain could exhaust the pool. Instead,
 * the first event on a thread starts a loop, and events raised while it is running are only recorded
 * and handled once the workflow that raised them has finished. Matching and executing each use their
 * own short transaction, one at a time, so a write never holds more than two connections (its own plus
 * the current step's) however long the chain gets. This class must therefore not open a transaction
 * itself.
 *
 * <p>Newly raised events go to the front of the remaining work, so everything a workflow sets off
 * finishes before the next workflow matched by the same event starts.
 *
 * <p>An event's {@code workflowChain} is the ordered ids of every workflow whose action led, directly
 * or transitively, to it. {@link #maxChainDepth} hard-stops a chain once it reaches that many hops.
 * Cycle detection skips a matched workflow whose id is already in the incoming chain --
 * {@code A -> B -> A} -- even when still under the depth cap; only that one workflow is skipped, not
 * the whole event. Both guards log the chain at {@code WARN} when they truncate it, {@code DEBUG}
 * otherwise, so a chain's full path is reconstructable from the logs.
 *
 * <p>A failing step is logged and skipped, like {@code WebhookDispatchService}'s best-effort-per-item
 * precedent: it must not stop any other workflow still waiting in the loop.
 */
@Component
@RequiredArgsConstructor
public class WorkflowEventListener {

    private static final Logger log = LoggerFactory.getLogger(WorkflowEventListener.class);

    @Value("${crm.workflow.max-chain-depth:5}")
    private int maxChainDepth;

    private final WorkflowMatcher workflowMatcher;
    private final WorkflowActionExecutor workflowActionExecutor;

    /** Events raised by the step the current thread's loop is running; null when no loop is running. */
    private final ThreadLocal<List<WorkflowTrigger>> raisedTriggers = new ThreadLocal<>();

    /** One unit of work; returns the work it gives rise to, which runs before anything already waiting. */
    private interface Step {
        List<Step> run();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInstanceCreated(InstanceCreatedEvent event) {
        handle(new WorkflowTrigger(WorkflowTriggerType.INSTANCE_CREATED, event.schemaInternalName(), event.instanceId(),
                null, event.workflowChain(), null));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInstanceUpdated(InstanceUpdatedEvent event) {
        handle(new WorkflowTrigger(WorkflowTriggerType.INSTANCE_UPDATED, event.schemaInternalName(), event.instanceId(),
                null, event.workflowChain(), null));
    }

    // WorkflowValidator still permanently rejects UPDATE_PROPERTY for an INSTANCE_DELETED-triggered
    // workflow (nothing left to write once the instance is gone); CUSTOM is the only action type that
    // can run here, using propertyValuesAtDeletion in place of a live read.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onInstanceDeleted(InstanceDeletedEvent event) {
        handle(new WorkflowTrigger(WorkflowTriggerType.INSTANCE_DELETED, event.schemaInternalName(), event.instanceId(),
                null, event.workflowChain(), event.propertyValuesAtDeletion()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPropertyValueChanged(InstancePropertyValueChangedEvent event) {
        handle(new WorkflowTrigger(WorkflowTriggerType.PROPERTY_VALUE_CHANGED, event.schemaInternalName(), event.instanceId(),
                event.propertyInternalName(), event.workflowChain(), null));
    }

    private void handle(WorkflowTrigger trigger) {
        List<WorkflowTrigger> raised = raisedTriggers.get();
        if (raised != null) {
            raised.add(trigger);
            return;
        }
        raisedTriggers.set(new ArrayList<>());
        try {
            Deque<Step> pending = new ArrayDeque<>();
            pending.push(() -> match(trigger));
            while (!pending.isEmpty()) {
                pending.pop().run().reversed().forEach(pending::push);
            }
        } finally {
            raisedTriggers.remove();
        }
    }

    private List<Step> match(WorkflowTrigger trigger) {
        if (trigger.chain().size() >= maxChainDepth) {
            log.warn("Workflow chain truncated by max-chain-depth ({}): schema={}, instanceId={}, chain={}",
                    maxChainDepth, trigger.schemaInternalName(), trigger.instanceId(), trigger.chain());
            return List.of();
        }
        List<MatchedWorkflow> matched;
        try {
            matched = workflowMatcher.findMatching(trigger);
        } catch (RuntimeException ex) {
            log.warn("Workflow matching failed: trigger={}, schema={}, instanceId={}, chain={}",
                    trigger.type(), trigger.schemaInternalName(), trigger.instanceId(), trigger.chain(), ex);
            return List.of();
        }
        List<Step> executions = new ArrayList<>();
        for (MatchedWorkflow workflow : matched) {
            if (trigger.chain().contains(workflow.id())) {
                log.warn("Workflow chain truncated by cycle detection: workflowId={}, name={}, schema={}, instanceId={}, chain={}",
                        workflow.id(), workflow.name(), trigger.schemaInternalName(), trigger.instanceId(), trigger.chain());
            } else {
                executions.add(() -> execute(trigger, workflow));
            }
        }
        return executions;
    }

    private List<Step> execute(WorkflowTrigger trigger, MatchedWorkflow workflow) {
        List<Long> resultingChain = new ArrayList<>(trigger.chain());
        resultingChain.add(workflow.id());
        log.debug("Workflow hop running: workflowId={}, name={}, schema={}, instanceId={}, chain={}",
                workflow.id(), workflow.name(), trigger.schemaInternalName(), trigger.instanceId(), resultingChain);
        try {
            workflowActionExecutor.execute(workflow.id(), trigger, List.copyOf(resultingChain));
        } catch (RuntimeException ex) {
            log.warn("Workflow execution failed: workflowId={}, name={}, schema={}, instanceId={}: {}",
                    workflow.id(), workflow.name(), trigger.schemaInternalName(), trigger.instanceId(), ex.getMessage());
        }
        // Collected even after a failure: a handler may have committed writes in a transaction of its own.
        List<WorkflowTrigger> raised = raisedTriggers.get();
        List<Step> followUps = raised.stream().<Step>map(next -> () -> match(next)).toList();
        raised.clear();
        return followUps;
    }
}
