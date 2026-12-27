package com.ronald.crm.workflow.handler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Sample {@link WorkflowActionHandler}, registered under bean name {@code notifySlack} -- the
 * {@code handlerKey} a {@code CUSTOM} action references to invoke it. Stands in for a real Slack
 * webhook call (this CRM has no actual Slack integration): logs what it would have sent, so it is safe
 * to wire into any workflow without an external dependency or side effect on instance data.
 */
@Component("notifySlack")
public class NotifySlackWorkflowActionHandler implements WorkflowActionHandler {

    private static final Logger log = LoggerFactory.getLogger(NotifySlackWorkflowActionHandler.class);

    @Override
    public void execute(WorkflowActionContext context) {
        // Test-only escape hatch: lets an integration test exercise "a CUSTOM handler throwing aborts
        // the rest of its own workflow's actions" without a second handler bean that exists only for
        // that purpose.
        if ("true".equals(context.actionParams().get("forceFailure"))) {
            throw new IllegalStateException("notifySlack: forced failure (actionParams.forceFailure=true)");
        }
        String channel = context.actionParams().getOrDefault("channel", "#general");
        String message = context.actionParams().getOrDefault("message", "(no message)");
        log.info("notifySlack: schema={}, instanceId={}, channel={}, message=\"{}\", propertyValues={}",
                context.schemaInternalName(), context.instanceId(), channel, message, context.propertyValues());
    }
}
