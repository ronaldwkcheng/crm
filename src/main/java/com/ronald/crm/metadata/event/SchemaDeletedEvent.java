package com.ronald.crm.metadata.event;

/** Published when a schema is deleted, inside the deleting transaction, so other modules can clean up what refers to it. */
public record SchemaDeletedEvent(String schemaInternalName) {
}
