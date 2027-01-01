package com.ronald.crm.instance.web.dto;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * One node of an instance search request's criteria tree: either a {@link PropertyCondition} leaf (a single
 * comparison, optionally traversing one association) or a {@link CompositeCondition} branch (AND/OR/NOT over
 * child nodes). The JSON discriminator ("type": "CONDITION" | "GROUP") is injected by Jackson rather than
 * stored as a record component, since neither record otherwise needs that field.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PropertyCondition.class, name = "CONDITION"),
        @JsonSubTypes.Type(value = CompositeCondition.class, name = "GROUP")
})
public sealed interface SearchCriteria permits PropertyCondition, CompositeCondition {
}
