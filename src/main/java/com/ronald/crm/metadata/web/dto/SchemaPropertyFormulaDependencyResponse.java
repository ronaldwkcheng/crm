package com.ronald.crm.metadata.web.dto;

import com.ronald.crm.metadata.domain.FormulaDependencyType;

public record SchemaPropertyFormulaDependencyResponse(
        FormulaDependencyType type,
        String propertyInternalName,
        String associationInternalName,
        String farSidePropertyInternalName) {
}
