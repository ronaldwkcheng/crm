package com.ronald.crm.workflow.listener;

import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import java.util.List;
import java.util.Map;

/**
 * One instance event, in the shape workflow matching and execution need regardless of its type.
 *
 * @param changedPropertyInternalName non-null only for {@code PROPERTY_VALUE_CHANGED}.
 * @param chain                       ids of the workflows that led to this event; empty for a direct write.
 * @param propertyValuesAtDeletion    encoded last known values; non-null only for {@code INSTANCE_DELETED}.
 */
record WorkflowTrigger(WorkflowTriggerType type, String schemaInternalName, Long instanceId,
                       String changedPropertyInternalName, List<Long> chain, Map<String, String> propertyValuesAtDeletion) {
}
