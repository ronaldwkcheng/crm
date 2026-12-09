package com.ronald.crm.metadata.domain;

/** What a {@link SchemaPropertyFormulaDependency} points at. */
public enum FormulaDependencyType {
    /** Another property on the same schema, read directly. */
    PROPERTY,
    /** A property read across a 1:1 {@link SchemaAssociation} on the linked instance. */
    ASSOCIATION
}
