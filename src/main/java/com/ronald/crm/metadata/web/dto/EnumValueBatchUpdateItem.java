package com.ronald.crm.metadata.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record EnumValueBatchUpdateItem(
        @NotBlank String itemValue,
        @NotNull @Valid EnumValueUpdateRequest request) {
}
