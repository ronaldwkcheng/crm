package com.ronald.crm.graphql.dto;

import com.ronald.crm.instance.web.dto.LogicalOperator;
import com.ronald.crm.instance.web.dto.SearchOperator;
import java.util.List;

/**
 * GraphQL-bound counterpart of {@code SearchCriteria} (REST): GraphQL has no union input type, so this is
 * one flat shape carrying both a {@code CONDITION} leaf's fields ({@code property}/{@code comparisonOperator}/
 * {@code value}) and a {@code GROUP} branch's fields ({@code logicalOperator}/{@code children}),
 * discriminated by {@code type}. {@code InstanceGraphQlController#toSearchCriteria} converts this into the
 * real sealed {@code SearchCriteria} tree and validates that the fields required for {@code type} are
 * actually present, since GraphQL's schema can't express that conditional requirement declaratively.
 */
public record SearchCriteriaInput(
        SearchCriteriaNodeType type,
        String property,
        SearchOperator comparisonOperator,
        Object value,
        LogicalOperator logicalOperator,
        List<SearchCriteriaInput> children) {
}
