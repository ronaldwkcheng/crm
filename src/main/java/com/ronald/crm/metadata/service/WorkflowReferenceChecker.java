package com.ronald.crm.metadata.service;

/**
 * Port implemented by the workflow module so metadata deletes can refuse to remove a property still
 * referenced by a {@code WorkflowDefinition} -- its trigger property, a condition, or an
 * {@code UPDATE_PROPERTY} action's target -- without the metadata package depending on workflow
 * repositories directly.
 */
public interface WorkflowReferenceChecker {

    boolean isReferencedByAWorkflow(String schemaInternalName, String propertyInternalName);
}
