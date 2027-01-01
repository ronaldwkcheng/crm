package com.ronald.crm.instance.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record InstanceSearchRequest(
        @NotNull @Valid SearchCriteria criteria, List<InstanceSort> sort, Integer page, Integer size) {
}
