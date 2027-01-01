package com.ronald.crm.instance.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * A single comparison in an instance search: "{@code property} {@code operator} {@code value}".
 * {@code property} is either a plain property internal name, evaluated on the instance itself (e.g.
 * {@code "email"}), or a dotted path naming one association to traverse forward followed by a property
 * internal name on the instance linked through it (e.g. {@code "order.total"} navigates the {@code order}
 * association forward and compares its target's {@code total}). Internal names never contain a dot (see
 * their {@code @Pattern}), so splitting on the first one is unambiguous. Only forward navigation is
 * supported this way; there is currently no dotted form for the inverse direction.
 * {@code value} is required for every operator except {@code IS_KNOWN}/{@code IS_NOT_KNOWN}, which is
 * validated when the request is executed rather than here.
 */
public record PropertyCondition(@NotBlank String property, @NotNull SearchOperator operator, Object value)
        implements SearchCriteria {
}
