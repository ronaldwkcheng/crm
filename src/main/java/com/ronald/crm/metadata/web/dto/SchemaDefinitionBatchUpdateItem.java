package com.ronald.crm.metadata.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record SchemaDefinitionBatchUpdateItem(
        @NotBlank String internalName,
        @NotNull @Valid SchemaDefinitionUpdateRequest request) {
}
