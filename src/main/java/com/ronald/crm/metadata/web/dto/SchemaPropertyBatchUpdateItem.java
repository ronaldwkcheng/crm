package com.ronald.crm.metadata.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record SchemaPropertyBatchUpdateItem(
        @NotBlank String internalName,
        @NotNull @Valid SchemaPropertyUpdateRequest request) {
}
