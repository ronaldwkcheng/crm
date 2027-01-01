package com.ronald.crm.graphql.dto;

/** Discriminates a {@link SearchCriteriaInput} node: a single comparison, or an AND/OR/NOT group. */
public enum SearchCriteriaNodeType {
    CONDITION,
    GROUP
}
