package com.ronald.crm.instance.event;

import java.time.Instant;

/**
 * Published after an instance update transaction commits, once per property whose decoded value
 * actually changed (a property absent from the update request, or re-written with the same value,
 * does not fire this). {@code oldValue}/{@code newValue} are {@code null} when the property had no
 * value before/after, and otherwise hold the same decoded type an {@code InstanceResponse} would
 * (e.g. {@link java.math.BigDecimal}, {@link java.time.LocalDate}).
 *
 * <p>{@code workflowDepth} is 0 for a direct API update and 1 for one caused by a
 * {@code WorkflowAction}; see {@code WorkflowEventListener}'s single-level recursion guard.
 */
public record InstancePropertyValueChangedEvent(String schemaInternalName, Long instanceId, String propertyInternalName,
                                                  Object oldValue, Object newValue, Instant occurredAt, int workflowDepth) {
}
