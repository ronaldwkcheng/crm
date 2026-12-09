package com.ronald.crm.metadata.web.dto;

import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;

/**
 * {@code resultType}, {@code formulaExpression} and {@code formulaDependencies} are only valid when
 * {@code propertyType == CALCULATED}; see {@link com.ronald.crm.metadata.validator.SchemaPropertyValidator#resolveFormula}.
 */
public record SchemaPropertyCreateRequest(
        @NotBlank String displayName,
        @NotBlank @Pattern(regexp = "^[a-zA-Z][a-zA-Z0-9_]*$", message = "must start with a letter and contain only letters, digits or underscores")
        String internalName,
        String summary,
        String description,
        @NotNull PropertyType propertyType,
        PropertyVisibility visibility,
        String enumTypeInternalName,
        String currencyCode,
        Boolean required,
        PropertyType resultType,
        String formulaExpression,
        List<SchemaPropertyFormulaDependencyRequest> formulaDependencies) {
}
