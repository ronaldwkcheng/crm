package com.ronald.crm.metadata.web.dto;

import com.ronald.crm.metadata.domain.FormulaDependencyType;
import jakarta.validation.constraints.NotNull;

/**
 * One declared input of a CALCULATED property's formula. For {@code type == PROPERTY}, only
 * {@code propertyInternalName} (another property on the same schema) is set. For
 * {@code type == ASSOCIATION}, {@code associationInternalName} (a 1:1 association reachable from this
 * schema) and {@code farSidePropertyInternalName} (a property on the linked schema) are both set.
 */
public record SchemaPropertyFormulaDependencyRequest(
        @NotNull FormulaDependencyType type,
        String propertyInternalName,
        String associationInternalName,
        String farSidePropertyInternalName) {
}
