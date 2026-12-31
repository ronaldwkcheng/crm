package com.ronald.crm.instance.event;

import java.util.List;

/**
 * The ordered ids of every {@code WorkflowDefinition} whose action led to the code currently running;
 * empty outside a workflow, e.g. for a direct API write. {@code InstanceService} stamps it on every
 * event it publishes, so {@code WorkflowEventListener}'s chain-depth and cycle guards cover any
 * instance write made during a workflow action, including one by a {@code CUSTOM} handler that knows
 * nothing about chains.
 *
 * <p>Lives next to the events rather than in the workflow package so the instance layer stays
 * independent of the workflow engine.
 *
 * <p>Bound to the current thread only. A handler that hands work to another thread must capture
 * {@link #current()} first and wrap that work in {@link #runWith}, or its writes start a new chain
 * that the guards can't connect to this one.
 */
public final class WorkflowChainContext {

    private static final ScopedValue<List<Long>> CHAIN = ScopedValue.newInstance();

    private WorkflowChainContext() {
    }

    public static List<Long> current() {
        return CHAIN.orElse(List.of());
    }

    /** Runs {@code action} with {@code chain} as {@link #current()}, restoring the previous one afterward. */
    public static void runWith(List<Long> chain, Runnable action) {
        ScopedValue.where(CHAIN, List.copyOf(chain)).run(action);
    }
}
