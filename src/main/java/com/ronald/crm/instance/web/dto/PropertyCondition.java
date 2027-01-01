package com.ronald.crm.instance.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * A single comparison in an instance search: "{@code property} {@code operator} {@code value}", evaluated
 * either on the instance itself ({@code association} null) or, to reach an associated property, on the
 * instance linked through the named association ({@code association} set, traversing exactly one hop).
 * {@code direction} disambiguates which way to navigate that association, and is required only when the
 * schema alone can't tell (a self-referencing bidirectional association), same as
 * {@link InstanceAssociationLinkRequest} and friends. {@code value} is required for every operator except
 * {@code IS_KNOWN}/{@code IS_NOT_KNOWN}, which is validated when the request is executed rather than here.
 */
public record PropertyCondition(
        String association,
        AssociationDirection direction,
        @NotBlank String property,
        @NotNull SearchOperator operator,
        Object value) implements SearchCriteria {
}
