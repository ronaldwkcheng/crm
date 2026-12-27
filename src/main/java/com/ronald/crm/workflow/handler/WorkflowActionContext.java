package com.ronald.crm.workflow.handler;

import java.util.Map;

/**
 * What a {@link WorkflowActionHandler} receives when its {@code CUSTOM} action runs.
 *
 * @param propertyValues the triggering instance's current property values, decoded the same way an
 *                        {@code InstanceResponse} would (e.g. {@link java.math.BigDecimal},
 *                        {@link java.time.LocalDate}) -- not the canonical encoded strings
 *                        {@code InstancePropertyValue#getValue()} stores.
 * @param actionParams    the action's freeform handler parameters (never {@code null}; an empty map
 *                         when none were configured).
 */
public record WorkflowActionContext(String schemaInternalName, Long instanceId,
                                     Map<String, Object> propertyValues, Map<String, String> actionParams) {
}
