package com.ronald.crm.workflow.domain;

/**
 * The instance-data event a {@link WorkflowDefinition} fires on. Deliberately narrower than
 * {@code WebhookEventType}: {@code INSTANCE_DELETED} is excluded because, by the time the deletion
 * commits, there is no instance left for a workflow action to act on.
 */
public enum WorkflowTriggerType {
    INSTANCE_CREATED,
    INSTANCE_UPDATED,
    PROPERTY_VALUE_CHANGED
}
