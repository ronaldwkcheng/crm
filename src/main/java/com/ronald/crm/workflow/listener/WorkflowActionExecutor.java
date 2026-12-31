package com.ronald.crm.workflow.listener;

import com.ronald.crm.instance.event.WorkflowChainContext;
import com.ronald.crm.instance.service.InstanceService;
import com.ronald.crm.instance.service.PropertyValueCodec;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import com.ronald.crm.workflow.domain.WorkflowAction;
import com.ronald.crm.workflow.domain.WorkflowDefinition;
import com.ronald.crm.workflow.handler.WorkflowActionContext;
import com.ronald.crm.workflow.handler.WorkflowActionHandler;
import com.ronald.crm.workflow.repository.WorkflowDefinitionRepository;
import com.ronald.crm.workflow.service.WorkflowActionParamsCodec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs one {@link WorkflowDefinition}'s {@link WorkflowAction}s, in {@code sequenceIndex} order,
 * against the triggering instance.
 *
 * <p>{@code UPDATE_PROPERTY} decodes the action's canonical {@code value} (already validated/encoded
 * by {@code WorkflowValidator} at workflow-save time, so this never re-validates user input) back into
 * its raw Java shape and feeds it through the real {@link InstanceService#update(String, Long,
 * InstanceUpdateRequest)} path -- so a workflow-driven property write still dispatches webhooks
 * and recomputes CALCULATED properties exactly like a direct API write would.
 *
 * <p>{@code CUSTOM} looks up the registered {@link WorkflowActionHandler} bean named
 * {@code action.getHandlerKey()} and invokes it with the triggering instance's current (decoded)
 * property values plus the action's {@code actionParams}. {@code WorkflowValidator} already rejects an
 * unregistered {@code handlerKey} at save time, but the lookup here still defends against the bean
 * having been removed/renamed since -- same reason {@code executeUpdateProperty} re-resolves its
 * target property instead of trusting it still exists. For an {@code INSTANCE_DELETED}-triggered
 * workflow the instance is already gone, so {@code propertyValuesAtDeletion} (non-null only in that
 * case) is decoded and used in place of a live {@code InstanceService#get} read -- the deleted
 * instance's last known property values, same as {@code WorkflowMatcher} used to match this
 * workflow's conditions.
 *
 * <p>{@code resultingWorkflowChain} is {@code workflow}'s own id appended to whatever chain led to it
 * running (computed by the caller, {@code WorkflowEventListener}). It is bound as
 * {@link WorkflowChainContext} while the actions run, so every instance event they cause is tagged
 * with it -- by {@code UPDATE_PROPERTY} or by a {@code CUSTOM} handler's own {@link InstanceService}
 * calls alike -- and the next hop's chain-depth and cycle checks see the full lineage, not just a
 * count.
 *
 * <p>An action that throws aborts the rest of this workflow's actions (a later action may depend on
 * an earlier one having succeeded); the caller catches per workflow, not per action, so one workflow
 * failing does not stop any other workflow matched by the same event. {@link #execute} runs each
 * workflow in one transaction of its own, so a failure rolls back exactly that workflow's writes. It
 * must be {@code REQUIRES_NEW}: the caller runs after the triggering write committed but before that
 * transaction is fully cleaned up, where plain {@code REQUIRED} could join the finished transaction.
 *
 * <p>The workflow is loaded here by id, since the transaction that matched it has already ended. One
 * deleted or deactivated since then is skipped.
 */
@Component
@RequiredArgsConstructor
public class WorkflowActionExecutor {

    private final WorkflowDefinitionRepository workflowDefinitionRepository;
    private final SchemaDefinitionService schemaDefinitionService;
    private final SchemaPropertyRepository schemaPropertyRepository;
    private final PropertyValueCodec propertyValueCodec;
    private final WorkflowActionParamsCodec actionParamsCodec;
    private final Map<String, WorkflowActionHandler> actionHandlers;
    private final InstanceService instanceService;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void execute(Long workflowId, WorkflowTrigger trigger, List<Long> resultingWorkflowChain) {
        WorkflowDefinition workflow = workflowDefinitionRepository.findById(workflowId)
                .filter(WorkflowDefinition::isActive)
                .orElse(null);
        if (workflow == null) {
            return;
        }
        SchemaDefinition schema = schemaDefinitionService.findByInternalNameOrThrow(trigger.schemaInternalName());
        WorkflowChainContext.runWith(resultingWorkflowChain, () -> {
            for (WorkflowAction action : workflow.getActions()) {
                switch (action.getActionType()) {
                    case UPDATE_PROPERTY -> executeUpdateProperty(schema, trigger.instanceId(), action);
                    case CUSTOM -> executeCustom(schema, trigger.instanceId(), action, trigger.propertyValuesAtDeletion());
                }
            }
        });
    }

    private void executeUpdateProperty(SchemaDefinition schema, Long instanceId, WorkflowAction action) {
        SchemaProperty property = schemaPropertyRepository
                .findBySchemaDefinitionAndInternalName(schema, action.getTargetPropertyInternalName())
                .orElseThrow(() -> new IllegalStateException(
                        "workflow action targets a property no longer on schema '" + schema.getInternalName()
                                + "': " + action.getTargetPropertyInternalName()));
        Object rawValue = propertyValueCodec.decode(property, action.getValue());
        Long currentVersion = instanceService.get(schema.getInternalName(), instanceId).version();
        InstanceUpdateRequest request = new InstanceUpdateRequest(Map.of(property.getInternalName(), rawValue), currentVersion);
        instanceService.update(schema.getInternalName(), instanceId, request);
    }

    private void executeCustom(SchemaDefinition schema, Long instanceId, WorkflowAction action, Map<String, String> preDeletionPropertySnapshot) {
        WorkflowActionHandler handler = actionHandlers.get(action.getHandlerKey());
        if (handler == null) {
            throw new IllegalStateException(
                    "workflow action references a handler no longer registered: " + action.getHandlerKey());
        }
        Map<String, Object> propertyValues = preDeletionPropertySnapshot != null
                ? decodePreDeletionSnapshot(schema, preDeletionPropertySnapshot)
                : instanceService.get(schema.getInternalName(), instanceId).properties();
        Map<String, String> actionParams = actionParamsCodec.decode(action.getActionParams());
        handler.execute(new WorkflowActionContext(
                schema.getInternalName(), instanceId, propertyValues, actionParams == null ? Map.of() : actionParams));
    }

    private Map<String, Object> decodePreDeletionSnapshot(SchemaDefinition schema, Map<String, String> encodedSnapshot) {
        Map<String, Object> decoded = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : encodedSnapshot.entrySet()) {
            SchemaProperty property = schemaPropertyRepository
                    .findBySchemaDefinitionAndInternalName(schema, entry.getKey())
                    .orElseThrow(() -> new IllegalStateException("workflow action's pre-deletion snapshot references a property no "
                            + "longer on schema '" + schema.getInternalName() + "': " + entry.getKey()));
            decoded.put(entry.getKey(), property.getPropertyType() == PropertyType.CALCULATED
                    ? propertyValueCodec.decodeCalculatedResult(property, entry.getValue())
                    : propertyValueCodec.decode(property, entry.getValue()));
        }
        return decoded;
    }
}
