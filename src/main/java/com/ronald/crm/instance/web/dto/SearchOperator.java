package com.ronald.crm.instance.web.dto;

/**
 * Comparison operators for an instance search {@link PropertyCondition}. Distinct from {@link FilterOperator}
 * (used by the older, flat-AND-only {@code /query} endpoint) since this one adds negation and
 * presence/absence checks that {@code /query} never needed. {@code EQ}/{@code NEQ} and
 * {@code CONTAINS}/{@code NOT_CONTAINS} compare text-backed property values case-insensitively.
 * {@code IS_KNOWN}/{@code IS_NOT_KNOWN} need no comparison value: they ask whether the property (on the
 * instance, or on the linked instance for an associated-property condition) has ever been set at all, since
 * an EAV property that was never written has no stored row rather than a null one.
 */
public enum SearchOperator {
    EQ,
    NEQ,
    GT,
    GTE,
    LT,
    LTE,
    CONTAINS,
    NOT_CONTAINS,
    IS_KNOWN,
    IS_NOT_KNOWN
}
