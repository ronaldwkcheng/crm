package com.ronald.crm.metadata.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record EnumTypeBatchUpdateItem(
        @NotBlank String internalName,
        @NotNull @Valid EnumTypeUpdateRequest request) {
}
