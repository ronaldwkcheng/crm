package com.ronald.crm.workflow.listener;

import com.ronald.crm.instance.service.InstanceService;
import com.ronald.crm.instance.service.PropertyValueCodec;
import com.ronald.crm.instance.web.dto.InstanceResponse;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.workflow.domain.WorkflowAction;
import com.ronald.crm.workflow.domain.WorkflowDefinition;
import com.ronald.crm.workflow.handler.WorkflowActionContext;
import com.ronald.crm.workflow.handler.WorkflowActionHandler;
import com.ronald.crm.workflow.service.WorkflowActionParamsCodec;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Runs one {@link WorkflowDefinition}'s {@link WorkflowAction}s, in {@code sequenceIndex} order,
 * against the triggering instance.
 *
 * <p>{@code UPDATE_PROPERTY} decodes the action's canonical {@code value} (already validated/encoded
 * by {@code WorkflowValidator} at workflow-save time, so this never re-validates user input) back into
 * its raw Java shape and feeds it through the real {@link InstanceService#update(String, Long,
 * InstanceUpdateRequest, List)} path -- so a workflow-driven property write still dispatches webhooks
 * and recomputes CALCULATED properties exactly like a direct API write would.
 *
 * <p>{@code CUSTOM} looks up the registered {@link WorkflowActionHandler} bean named
 * {@code action.getHandlerKey()} and invokes it with the triggering instance's current (decoded)
 * property values plus the action's {@code actionParams}. {@code WorkflowValidator} already rejects an
 * unregistered {@code handlerKey} at save time, but the lookup here still defends against the bean
 * having been removed/renamed since -- same reason {@code executeUpdateProperty} re-resolves its
 * target property instead of trusting it still exists.
 *
 * <p>{@code resultingWorkflowChain} is {@code workflow}'s own id appended to whatever chain led to it
 * running (computed by the caller, {@code WorkflowEventListener}), and is what every instance event
 * this execution causes gets tagged with -- so the next hop's chain-depth and cycle checks see the
 * full lineage, not just a count. {@code CUSTOM} doesn't publish an instance event itself, so it has
 * no need for the chain.
 *
 * <p>An action that throws aborts the rest of this workflow's actions (a later action may depend on
 * an earlier one having succeeded); the caller catches per workflow, not per action, so one workflow
 * failing does not stop any other workflow matched by the same event.
 */
@Component
@RequiredArgsConstructor
public class WorkflowActionExecutor {

    private final SchemaPropertyRepository schemaPropertyRepository;
    private final PropertyValueCodec propertyValueCodec;
    private final WorkflowActionParamsCodec actionParamsCodec;
    private final Map<String, WorkflowActionHandler> actionHandlers;
    private final InstanceService instanceService;

    public void execute(SchemaDefinition schema, Long instanceId, WorkflowDefinition workflow, List<Long> resultingWorkflowChain) {
        for (WorkflowAction action : workflow.getActions()) {
            switch (action.getActionType()) {
                case UPDATE_PROPERTY -> executeUpdateProperty(schema, instanceId, action, resultingWorkflowChain);
                case CUSTOM -> executeCustom(schema, instanceId, action);
            }
        }
    }

    private void executeUpdateProperty(SchemaDefinition schema, Long instanceId, WorkflowAction action, List<Long> resultingWorkflowChain) {
        SchemaProperty property = schemaPropertyRepository
                .findBySchemaDefinitionAndInternalName(schema, action.getTargetPropertyInternalName())
                .orElseThrow(() -> new IllegalStateException(
                        "workflow action targets a property no longer on schema '" + schema.getInternalName()
                                + "': " + action.getTargetPropertyInternalName()));
        Object rawValue = propertyValueCodec.decode(property, action.getValue());
        Long currentVersion = instanceService.get(schema.getInternalName(), instanceId).version();
        InstanceUpdateRequest request = new InstanceUpdateRequest(Map.of(property.getInternalName(), rawValue), currentVersion);
        instanceService.update(schema.getInternalName(), instanceId, request, resultingWorkflowChain);
    }

    private void executeCustom(SchemaDefinition schema, Long instanceId, WorkflowAction action) {
        WorkflowActionHandler handler = actionHandlers.get(action.getHandlerKey());
        if (handler == null) {
            throw new IllegalStateException(
                    "workflow action references a handler no longer registered: " + action.getHandlerKey());
        }
        InstanceResponse instance = instanceService.get(schema.getInternalName(), instanceId);
        Map<String, String> actionParams = actionParamsCodec.decode(action.getActionParams());
        handler.execute(new WorkflowActionContext(
                schema.getInternalName(), instanceId, instance.properties(), actionParams == null ? Map.of() : actionParams));
    }
}
