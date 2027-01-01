package com.ronald.crm.instance.web.dto;

/** How a {@link CompositeCondition}'s children combine. {@code NOT} takes exactly one child. */
public enum LogicalOperator {
    AND,
    OR,
    NOT
}
