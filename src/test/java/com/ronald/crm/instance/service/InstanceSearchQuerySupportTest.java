package com.ronald.crm.instance.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.instance.web.dto.CompositeCondition;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.LogicalOperator;
import com.ronald.crm.instance.web.dto.PropertyCondition;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import com.ronald.crm.instance.web.dto.SearchOperator;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import com.ronald.crm.metadata.service.SchemaPropertyService;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * Phase 2 of the generic instance search: own-property leaf conditions plus AND/OR/NOT composition,
 * executed for real against H2 through {@link InstanceSearchQuerySupport#buildWhereExpression}. Associated
 * (dotted-path) conditions come in phase 3, so they aren't exercised here.
 */
@SpringBootTest
@Transactional
class InstanceSearchQuerySupportTest {

    private static final String SCHEMA = "search_support_test";

    @Autowired
    private SchemaDefinitionService schemaDefinitionService;
    @Autowired
    private SchemaPropertyService schemaPropertyService;
    @Autowired
    private InstanceService instanceService;
    @Autowired
    private SchemaPropertyRepository schemaPropertyRepository;
    @Autowired
    private InstanceSearchQuerySupport searchQuerySupport;
    @Autowired
    private EntityManager entityManager;

    private SchemaDefinition schema;
    private Map<String, SchemaProperty> propertiesByName;

    @BeforeEach
    void seedData() {
        schemaDefinitionService.create(new SchemaDefinitionCreateRequest("Search Support Test", SCHEMA, null, null));
        schemaPropertyService.create(SCHEMA, new SchemaPropertyCreateRequest(
                "Status", "status", null, null, PropertyType.STRING, null, null, null, null, null, null, null));
        schemaPropertyService.create(SCHEMA, new SchemaPropertyCreateRequest(
                "Email", "email", null, null, PropertyType.EMAIL, null, null, null, null, null, null, null));
        schemaPropertyService.create(SCHEMA, new SchemaPropertyCreateRequest(
                "Amount", "amount", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));
        schemaPropertyService.create(SCHEMA, new SchemaPropertyCreateRequest(
                "Nickname", "nickname", null, null, PropertyType.STRING, null, null, null, null, null, null, null));

        schema = schemaDefinitionService.findByInternalNameOrThrow(SCHEMA);
        propertiesByName = schemaPropertyRepository.findBySchemaDefinition(schema).stream()
                .collect(Collectors.toMap(SchemaProperty::getInternalName, p -> p));

        instanceService.create(SCHEMA, new InstanceCreateRequest(
                Map.of("status", "Active", "email", "Jane@Example.com", "amount", 100, "nickname", "Janey")));
        instanceService.create(SCHEMA, new InstanceCreateRequest(
                Map.of("status", "active", "email", "john@sample.com", "amount", 50)));
        instanceService.create(SCHEMA, new InstanceCreateRequest(
                Map.of("status", "INACTIVE", "email", "carol@example.com", "amount", 10)));
    }

    private long countMatching(SearchCriteria criteria) {
        Map<String, Object> params = new LinkedHashMap<>();
        String whereExpression = searchQuerySupport.buildWhereExpression(criteria, schema, propertiesByName, params);

        String jpql = "SELECT i FROM SchemaInstance i WHERE i.schemaDefinition.id = :schemaId AND " + whereExpression;
        var query = entityManager.createQuery(jpql, SchemaInstance.class);
        query.setParameter("schemaId", schema.getId());
        params.forEach(query::setParameter);
        return query.getResultList().size();
    }

    @Test
    void equalsComparesTextPropertiesCaseInsensitively() {
        SearchCriteria criteria = new PropertyCondition("status", SearchOperator.EQ, "active");

        assertThat(countMatching(criteria)).isEqualTo(2);
    }

    @Test
    void notEqualsComparesTextPropertiesCaseInsensitively() {
        SearchCriteria criteria = new PropertyCondition("status", SearchOperator.NEQ, "active");

        assertThat(countMatching(criteria)).isEqualTo(1);
    }

    @Test
    void containsComparesTextPropertiesCaseInsensitively() {
        SearchCriteria criteria = new PropertyCondition("email", SearchOperator.CONTAINS, "EXAMPLE.COM");

        assertThat(countMatching(criteria)).isEqualTo(2);
    }

    @Test
    void notContainsComparesTextPropertiesCaseInsensitively() {
        SearchCriteria criteria = new PropertyCondition("email", SearchOperator.NOT_CONTAINS, "EXAMPLE.COM");

        assertThat(countMatching(criteria)).isEqualTo(1);
    }

    @Test
    void comparesNumberPropertiesTyped() {
        SearchCriteria criteria = new PropertyCondition("amount", SearchOperator.GTE, 50);

        assertThat(countMatching(criteria)).isEqualTo(2);
    }

    @Test
    void isKnownFindsInstancesWithTheValueSet() {
        SearchCriteria criteria = new PropertyCondition("nickname", SearchOperator.IS_KNOWN, null);

        assertThat(countMatching(criteria)).isEqualTo(1);
    }

    @Test
    void isNotKnownFindsInstancesMissingTheValueEntirely() {
        SearchCriteria criteria = new PropertyCondition("nickname", SearchOperator.IS_NOT_KNOWN, null);

        assertThat(countMatching(criteria)).isEqualTo(2);
    }

    @Test
    void andCombinesConditions() {
        SearchCriteria criteria = new CompositeCondition(LogicalOperator.AND, List.of(
                new PropertyCondition("status", SearchOperator.EQ, "active"),
                new PropertyCondition("amount", SearchOperator.GT, 60)));

        assertThat(countMatching(criteria)).isEqualTo(1);
    }

    @Test
    void orCombinesConditions() {
        SearchCriteria criteria = new CompositeCondition(LogicalOperator.OR, List.of(
                new PropertyCondition("status", SearchOperator.EQ, "inactive"),
                new PropertyCondition("amount", SearchOperator.GT, 90)));

        assertThat(countMatching(criteria)).isEqualTo(2);
    }

    @Test
    void notNegatesItsSingleChild() {
        SearchCriteria criteria = new CompositeCondition(LogicalOperator.NOT, List.of(
                new PropertyCondition("status", SearchOperator.EQ, "active")));

        assertThat(countMatching(criteria)).isEqualTo(1);
    }

    @Test
    void nestedAndOrNotComposesCorrectly() {
        SearchCriteria criteria = new CompositeCondition(LogicalOperator.AND, List.of(
                new PropertyCondition("amount", SearchOperator.GT, 0),
                new CompositeCondition(LogicalOperator.NOT, List.of(
                        new CompositeCondition(LogicalOperator.OR, List.of(
                                new PropertyCondition("status", SearchOperator.EQ, "inactive"),
                                new PropertyCondition("amount", SearchOperator.GTE, 100)))))));

        assertThat(countMatching(criteria)).isEqualTo(1);
    }
}
