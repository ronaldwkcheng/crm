package com.ronald.crm.instance.service;

import com.ronald.crm.common.exception.ValidationException;
import com.ronald.crm.instance.web.dto.CompositeCondition;
import com.ronald.crm.instance.web.dto.LogicalOperator;
import com.ronald.crm.instance.web.dto.PropertyCondition;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import com.ronald.crm.instance.web.dto.SearchOperator;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.SchemaAssociationService;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Builds the boolean JPQL WHERE expression for a {@link SearchCriteria} tree, for the {@code i} alias of a
 * {@code FROM SchemaInstance i} query. Unlike {@link InstanceEavQuerySupport#appendFilterJoins}, which adds
 * one top-level JOIN per AND-only filter, each leaf here becomes its own correlated
 * {@code EXISTS}/{@code NOT EXISTS} subquery, so AND/OR/NOT on {@link CompositeCondition} is just plain
 * boolean composition of those subquery expressions rather than something JOINs could express.
 * {@code EQ}/{@code NEQ} and {@code CONTAINS}/{@code NOT_CONTAINS} compare text-backed property values
 * (those with no {@link PropertyValueCodec#castTargetType}) case-insensitively, via {@code UPPER(...)} on
 * both sides; other operators and property types compare as {@link InstanceEavQuerySupport#valueExpression}
 * already casts them.
 *
 * <p>A {@link PropertyCondition} whose {@code property} contains a dot names one association to traverse
 * forward (by internal name) plus a property on the instance linked through it: the association's source
 * schema must be the schema being searched, since this phase only supports forward navigation (see
 * {@link PropertyCondition}'s javadoc). That leaf's subquery joins through {@code InstanceAssociation}
 * instead of reading {@code i}'s own {@code InstancePropertyValue} rows directly.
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
    private final SchemaAssociationService schemaAssociationService;
    private final SchemaPropertyRepository schemaPropertyRepository;

    /** A single mutable counter, threaded through one recursive build, so every leaf gets a unique alias/param suffix. */
    private static final class AliasSequence {
        private int next;

        int nextIndex() {
            return next++;
        }
    }

    /** Builds the WHERE expression for {@code criteria} against the {@code i} alias, filling {@code params}. */
    public String buildWhereExpression(SearchCriteria criteria, SchemaDefinition schema,
                                        Map<String, SchemaProperty> propertiesByName, Map<String, Object> params) {
        return buildExpression(criteria, schema, propertiesByName, params, new AliasSequence());
    }

    private String buildExpression(SearchCriteria criteria, SchemaDefinition schema,
                                    Map<String, SchemaProperty> propertiesByName, Map<String, Object> params,
                                    AliasSequence sequence) {
        return switch (criteria) {
            case PropertyCondition condition -> buildPropertyCondition(condition, schema, propertiesByName, params, sequence);
            case CompositeCondition composite -> buildComposite(composite, schema, propertiesByName, params, sequence);
        };
    }

    private String buildComposite(CompositeCondition composite, SchemaDefinition schema,
                                   Map<String, SchemaProperty> propertiesByName, Map<String, Object> params,
                                   AliasSequence sequence) {
        List<SearchCriteria> children = composite.children();
        if (composite.operator() == LogicalOperator.NOT) {
            if (children.size() != 1) {
                throw new ValidationException("NOT must have exactly one child condition");
            }
            return "NOT (" + buildExpression(children.get(0), schema, propertiesByName, params, sequence) + ")";
        }

        String joiner = composite.operator() == LogicalOperator.AND ? " AND " : " OR ";
        return children.stream()
                .map(child -> buildExpression(child, schema, propertiesByName, params, sequence))
                .collect(Collectors.joining(joiner, "(", ")"));
    }

    private String buildPropertyCondition(PropertyCondition condition, SchemaDefinition schema,
                                           Map<String, SchemaProperty> propertiesByName, Map<String, Object> params,
                                           AliasSequence sequence) {
        int dotIndex = condition.property().indexOf('.');
        if (dotIndex < 0) {
            return buildOwnPropertyCondition(condition.property(), condition.operator(), condition.value(),
                    propertiesByName, params, sequence);
        }

        String associationInternalName = condition.property().substring(0, dotIndex);
        String targetPropertyName = condition.property().substring(dotIndex + 1);
        return buildAssociatedPropertyCondition(associationInternalName, targetPropertyName, schema,
                condition.operator(), condition.value(), params, sequence);
    }

    private String buildOwnPropertyCondition(String propertyName, SearchOperator operator, Object value,
                                              Map<String, SchemaProperty> propertiesByName, Map<String, Object> params,
                                              AliasSequence sequence) {
        SchemaProperty property = eavQuerySupport.requireProperty(propertiesByName, propertyName);
        int index = sequence.nextIndex();
        String alias = "s" + index;
        String pidParam = "pid" + index;
        params.put(pidParam, property.getId());

        String existsBody = "SELECT 1 FROM InstancePropertyValue " + alias + " WHERE " + alias + ".instance = i "
                + "AND " + alias + ".property.id = :" + pidParam;

        if (operator == SearchOperator.IS_KNOWN) {
            return "EXISTS (" + existsBody + ")";
        }
        if (operator == SearchOperator.IS_NOT_KNOWN) {
            return "NOT EXISTS (" + existsBody + ")";
        }
        requireValue(propertyName, operator, value);

        String comparison = buildComparison(alias, property, operator, value, "val" + index, params);
        return "EXISTS (" + existsBody + " AND " + comparison + ")";
    }

    private String buildAssociatedPropertyCondition(String associationInternalName, String targetPropertyName,
                                                     SchemaDefinition schema, SearchOperator operator, Object value,
                                                     Map<String, Object> params, AliasSequence sequence) {
        SchemaAssociation association = schemaAssociationService.findByInternalNameOrThrow(associationInternalName);
        if (!association.getSourceSchema().getId().equals(schema.getId())) {
            throw new ValidationException("Association '" + associationInternalName
                    + "' cannot be navigated forward from schema '" + schema.getInternalName() + "'");
        }

        SchemaDefinition targetSchema = association.getTargetSchema();
        SchemaProperty property = schemaPropertyRepository
                .findBySchemaDefinitionAndInternalName(targetSchema, targetPropertyName)
                .orElseThrow(() -> new ValidationException(
                        "Unknown property '" + targetPropertyName + "' on schema '" + targetSchema.getInternalName() + "'"));

        int index = sequence.nextIndex();
        String assocAlias = "a" + index;
        String valueAlias = "s" + index;
        String assocIdParam = "assocId" + index;
        String pidParam = "pid" + index;
        params.put(assocIdParam, association.getId());
        params.put(pidParam, property.getId());

        String existsBody = "SELECT 1 FROM InstanceAssociation " + assocAlias + " JOIN InstancePropertyValue " + valueAlias
                + " ON " + valueAlias + ".instance = " + assocAlias + ".targetInstance AND " + valueAlias
                + ".property.id = :" + pidParam + " WHERE " + assocAlias + ".association.id = :" + assocIdParam
                + " AND " + assocAlias + ".sourceInstance = i";

        if (operator == SearchOperator.IS_KNOWN) {
            return "EXISTS (" + existsBody + ")";
        }
        if (operator == SearchOperator.IS_NOT_KNOWN) {
            return "NOT EXISTS (" + existsBody + ")";
        }
        requireValue(associationInternalName + "." + targetPropertyName, operator, value);

        String comparison = buildComparison(valueAlias, property, operator, value, "val" + index, params);
        return "EXISTS (" + existsBody + " AND " + comparison + ")";
    }

    private void requireValue(String propertyPath, SearchOperator operator, Object value) {
        if (value == null) {
            throw new ValidationException("Missing value for operator " + operator + " on property " + propertyPath);
        }
    }

    /** The JPQL fragment comparing {@code alias}'s value to a newly-bound {@code valParam}, filling {@code params}. */
    private String buildComparison(String alias, SchemaProperty property, SearchOperator operator, Object value,
                                    String valParam, Map<String, Object> params) {
        if (operator == SearchOperator.CONTAINS || operator == SearchOperator.NOT_CONTAINS) {
            String like = operator == SearchOperator.CONTAINS ? "LIKE" : "NOT LIKE";
            params.put(valParam, "%" + value + "%");
            return "UPPER(" + alias + ".value) " + like + " UPPER(:" + valParam + ")";
        }
        if ((operator == SearchOperator.EQ || operator == SearchOperator.NEQ)
                && codec.castTargetType(property.getPropertyType()) == null) {
            params.put(valParam, codec.parseFilterValue(property.getPropertyType(), value));
            return "UPPER(" + alias + ".value) " + SQL_OPERATORS.get(operator) + " UPPER(:" + valParam + ")";
        }
        String column = eavQuerySupport.valueExpression(alias, property);
        params.put(valParam, codec.parseFilterValue(property.getPropertyType(), value));
        return column + " " + SQL_OPERATORS.get(operator) + " :" + valParam;
    }
}
