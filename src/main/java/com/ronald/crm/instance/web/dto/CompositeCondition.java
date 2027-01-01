package com.ronald.crm.instance.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * An AND/OR/NOT group over child criteria. {@code NOT} must have exactly one child; that rule is checked
 * when the request is executed, not here, since it depends on {@code operator}'s value rather than being a
 * shape jakarta.validation can express declaratively.
 */
public record CompositeCondition(
        @NotNull LogicalOperator operator,
        @NotEmpty @Valid List<SearchCriteria> children) implements SearchCriteria {
}
