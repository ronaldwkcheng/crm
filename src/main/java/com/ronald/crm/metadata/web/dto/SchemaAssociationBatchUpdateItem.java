package com.ronald.crm.metadata.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record SchemaAssociationBatchUpdateItem(
        @NotBlank String internalName,
        @NotNull @Valid SchemaAssociationUpdateRequest request) {
}
