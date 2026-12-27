package com.ronald.crm.workflow.handler;

/**
 * Application-defined logic a {@code CUSTOM} {@code WorkflowAction} invokes by Spring bean name
 * ({@code WorkflowAction#getHandlerKey()}). Deliberately not arbitrary script execution: a handler is
 * code the dev team already wrote, compiled, reviewed and deployed as a bean, not something a
 * workflow author supplies at save time -- {@code WorkflowValidator} rejects any {@code handlerKey}
 * that doesn't resolve to one of these beans.
 *
 * <p>Runs synchronously, in the same ordered action sequence as any {@code UPDATE_PROPERTY} action in
 * the same workflow: an exception here aborts the rest of that workflow's actions (a later action may
 * depend on this one having succeeded), but {@code WorkflowEventListener} catches it at the
 * per-workflow level, so it never stops another workflow matched by the same event, nor the
 * triggering write itself. A handler that needs to do slow work should dispatch it asynchronously
 * itself rather than block here.
 */
public interface WorkflowActionHandler {

    void execute(WorkflowActionContext context);
}
