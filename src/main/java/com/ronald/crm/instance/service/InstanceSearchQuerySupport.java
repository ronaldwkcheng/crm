package com.ronald.crm.instance.service;

import com.ronald.crm.common.exception.ValidationException;
import com.ronald.crm.instance.web.dto.CompositeCondition;
import com.ronald.crm.instance.web.dto.LogicalOperator;
import com.ronald.crm.instance.web.dto.PropertyCondition;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import com.ronald.crm.instance.web.dto.SearchOperator;
import com.ronald.crm.metadata.domain.SchemaProperty;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Builds the boolean JPQL WHERE expression for a {@link SearchCriteria} tree, for the {@code i} alias of a
 * {@code FROM SchemaInstance i} query. Unlike {@link InstanceEavQuerySupport#appendFilterJoins}, which adds
 * one top-level JOIN per AND-only filter, each leaf here becomes its own correlated
 * {@code EXISTS}/{@code NOT EXISTS} subquery against {@code InstancePropertyValue}, so AND/OR/NOT on
 * {@link CompositeCondition} is just plain boolean composition of those subquery expressions rather than
 * something JOINs could express. {@code EQ}/{@code NEQ} and {@code CONTAINS}/{@code NOT_CONTAINS} compare
 * text-backed property values (those with no {@link PropertyValueCodec#castTargetType}) case-insensitively,
 * via {@code UPPER(...)} on both sides; other operators and property types compare as
 * {@link InstanceEavQuerySupport#valueExpression} already casts them.
 *
 * <p>This phase only resolves a leaf's own property on the instance ({@code i}) itself; a dotted
 * {@code association.property} path (see {@link PropertyCondition}) is not yet supported here.
 */
@Component
@RequiredArgsConstructor
public class InstanceSearchQuerySupport {

    private static final Map<SearchOperator, String> SQL_OPERATORS = Map.of(
            SearchOperator.EQ, "=",
            SearchOperator.NEQ, "<>",
            SearchOperator.GT, ">",
            SearchOperator.GTE, ">=",
            SearchOperator.LT, "<",
            SearchOperator.LTE, "<=");

    private final InstanceEavQuerySupport eavQuerySupport;
    private final PropertyValueCodec codec;

    /** A single mutable counter, threaded through one recursive build, so every leaf gets a unique alias/param suffix. */
    private static final class AliasSequence {
        private int next;

        int nextIndex() {
            return next++;
        }
    }

    /** Builds the WHERE expression for {@code criteria} against the {@code i} alias, filling {@code params}. */
    public String buildWhereExpression(SearchCriteria criteria, Map<String, SchemaProperty> propertiesByName,
                                        Map<String, Object> params) {
        return buildExpression(criteria, propertiesByName, params, new AliasSequence());
    }

    private String buildExpression(SearchCriteria criteria, Map<String, SchemaProperty> propertiesByName,
                                    Map<String, Object> params, AliasSequence sequence) {
        return switch (criteria) {
            case PropertyCondition condition -> buildPropertyCondition(condition, propertiesByName, params, sequence);
            case CompositeCondition composite -> buildComposite(composite, propertiesByName, params, sequence);
        };
    }

    private String buildComposite(CompositeCondition composite, Map<String, SchemaProperty> propertiesByName,
                                   Map<String, Object> params, AliasSequence sequence) {
        List<SearchCriteria> children = composite.children();
        if (composite.operator() == LogicalOperator.NOT) {
            if (children.size() != 1) {
                throw new ValidationException("NOT must have exactly one child condition");
            }
            return "NOT (" + buildExpression(children.get(0), propertiesByName, params, sequence) + ")";
        }

        String joiner = composite.operator() == LogicalOperator.AND ? " AND " : " OR ";
        return children.stream()
                .map(child -> buildExpression(child, propertiesByName, params, sequence))
                .collect(Collectors.joining(joiner, "(", ")"));
    }

    private String buildPropertyCondition(PropertyCondition condition, Map<String, SchemaProperty> propertiesByName,
                                           Map<String, Object> params, AliasSequence sequence) {
        if (condition.property().indexOf('.') >= 0) {
            throw new ValidationException(
                    "Associated-property conditions are not supported yet: " + condition.property());
        }

        SchemaProperty property = eavQuerySupport.requireProperty(propertiesByName, condition.property());
        int index = sequence.nextIndex();
        String alias = "s" + index;
        String pidParam = "pid" + index;
        params.put(pidParam, property.getId());

        String existsBody = "SELECT 1 FROM InstancePropertyValue " + alias + " WHERE " + alias + ".instance = i "
                + "AND " + alias + ".property.id = :" + pidParam;

        SearchOperator operator = condition.operator();
        if (operator == SearchOperator.IS_KNOWN) {
            return "EXISTS (" + existsBody + ")";
        }
        if (operator == SearchOperator.IS_NOT_KNOWN) {
            return "NOT EXISTS (" + existsBody + ")";
        }
        if (condition.value() == null) {
            throw new ValidationException(
                    "Missing value for operator " + operator + " on property " + condition.property());
        }

        String valParam = "val" + index;
        String comparison;
        if (operator == SearchOperator.CONTAINS || operator == SearchOperator.NOT_CONTAINS) {
            String like = operator == SearchOperator.CONTAINS ? "LIKE" : "NOT LIKE";
            comparison = "UPPER(" + alias + ".value) " + like + " UPPER(:" + valParam + ")";
            params.put(valParam, "%" + condition.value() + "%");
        } else if ((operator == SearchOperator.EQ || operator == SearchOperator.NEQ)
                && codec.castTargetType(property.getPropertyType()) == null) {
            comparison = "UPPER(" + alias + ".value) " + SQL_OPERATORS.get(operator) + " UPPER(:" + valParam + ")";
            params.put(valParam, codec.parseFilterValue(property.getPropertyType(), condition.value()));
        } else {
            String column = eavQuerySupport.valueExpression(alias, property);
            comparison = column + " " + SQL_OPERATORS.get(operator) + " :" + valParam;
            params.put(valParam, codec.parseFilterValue(property.getPropertyType(), condition.value()));
        }

        return "EXISTS (" + existsBody + " AND " + comparison + ")";
    }
}
