package com.ronald.crm.instance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ronald.crm.common.exception.ValidationException;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.instance.web.dto.AssociationDirection;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.PropertyCondition;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import com.ronald.crm.instance.web.dto.SearchOperator;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.SchemaAssociationService;
import com.ronald.crm.metadata.service.SchemaDefinitionService;
import com.ronald.crm.metadata.service.SchemaPropertyService;
import com.ronald.crm.metadata.web.dto.SchemaAssociationCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * Phase 3 of the generic instance search: a {@code PropertyCondition} whose property is a dotted path
 * (e.g. {@code "orders.total"}) traverses one association forward, by internal name, and compares a
 * property on the linked instance instead of the searched instance's own. Only forward navigation is
 * supported (see {@link PropertyCondition}'s javadoc), so navigating from the association's target schema
 * is rejected rather than silently trying the inverse direction.
 */
@SpringBootTest
@Transactional
class InstanceSearchQuerySupportAssociatedPropertyTest {

    private static final String CUSTOMER_SCHEMA = "search_assoc_customer_test";
    private static final String ORDER_SCHEMA = "search_assoc_order_test";
    private static final String ASSOCIATION = "searchAssocOrders";

    @Autowired
    private SchemaDefinitionService schemaDefinitionService;
    @Autowired
    private SchemaPropertyService schemaPropertyService;
    @Autowired
    private SchemaAssociationService schemaAssociationService;
    @Autowired
    private InstanceService instanceService;
    @Autowired
    private InstanceAssociationService instanceAssociationService;
    @Autowired
    private SchemaPropertyRepository schemaPropertyRepository;
    @Autowired
    private InstanceSearchQuerySupport searchQuerySupport;
    @Autowired
    private EntityManager entityManager;

    private SchemaDefinition customerSchema;
    private SchemaDefinition orderSchema;
    private Map<String, SchemaProperty> customerPropertiesByName;
    private Map<String, SchemaProperty> orderPropertiesByName;

    @BeforeEach
    void seedData() {
        schemaDefinitionService.create(new SchemaDefinitionCreateRequest("Search Assoc Customer Test", CUSTOMER_SCHEMA, null, null));
        schemaPropertyService.create(CUSTOMER_SCHEMA, new SchemaPropertyCreateRequest(
                "Name", "name", null, null, PropertyType.STRING, null, null, null, null, null, null, null));

        schemaDefinitionService.create(new SchemaDefinitionCreateRequest("Search Assoc Order Test", ORDER_SCHEMA, null, null));
        schemaPropertyService.create(ORDER_SCHEMA, new SchemaPropertyCreateRequest(
                "Total", "total", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));
        schemaPropertyService.create(ORDER_SCHEMA, new SchemaPropertyCreateRequest(
                "Status", "status", null, null, PropertyType.STRING, null, null, null, null, null, null, null));

        schemaAssociationService.create(new SchemaAssociationCreateRequest(
                "Search Assoc Orders", ASSOCIATION, null, null, CUSTOMER_SCHEMA, ORDER_SCHEMA,
                AssociationCardinality.ONE_TO_MANY, false, "orders", null));

        customerSchema = schemaDefinitionService.findByInternalNameOrThrow(CUSTOMER_SCHEMA);
        orderSchema = schemaDefinitionService.findByInternalNameOrThrow(ORDER_SCHEMA);
        customerPropertiesByName = schemaPropertyRepository.findBySchemaDefinition(customerSchema).stream()
                .collect(Collectors.toMap(SchemaProperty::getInternalName, p -> p));
        orderPropertiesByName = schemaPropertyRepository.findBySchemaDefinition(orderSchema).stream()
                .collect(Collectors.toMap(SchemaProperty::getInternalName, p -> p));

        long alice = createCustomer("Alice");
        long bob = createCustomer("Bob");
        createCustomer("Carol");
        createCustomer("Dave");

        link(alice, createOrder(Map.of("total", 100, "status", "Paid")));
        link(alice, createOrder(Map.of("total", 30, "status", "Pending")));
        link(bob, createOrder(Map.of("total", 500, "status", "Paid")));
        // Carol has an order with status but no total set, to tell "has an order" apart from "that
        // order's total is known". Dave has no orders at all.
        long carol = customerIdByName("Carol");
        link(carol, createOrder(Map.of("status", "Pending")));
    }

    private long createCustomer(String name) {
        return instanceService.create(CUSTOMER_SCHEMA, new InstanceCreateRequest(Map.of("name", name))).id();
    }

    private long customerIdByName(String name) {
        Map<String, Object> params = new LinkedHashMap<>();
        SearchCriteria criteria = new PropertyCondition("name", SearchOperator.EQ, name);
        String whereExpression = searchQuerySupport.buildWhereExpression(criteria, customerSchema, customerPropertiesByName, params);
        var query = entityManager.createQuery(
                "SELECT i FROM SchemaInstance i WHERE i.schemaDefinition.id = :schemaId AND " + whereExpression,
                SchemaInstance.class);
        query.setParameter("schemaId", customerSchema.getId());
        params.forEach(query::setParameter);
        return query.getSingleResult().getId();
    }

    private long createOrder(Map<String, Object> properties) {
        return instanceService.create(ORDER_SCHEMA, new InstanceCreateRequest(properties)).id();
    }

    private void link(long customerId, long orderId) {
        instanceAssociationService.link(CUSTOMER_SCHEMA, customerId, ASSOCIATION, orderId, AssociationDirection.FORWARD);
    }

    private long countMatchingCustomers(SearchCriteria criteria) {
        Map<String, Object> params = new LinkedHashMap<>();
        String whereExpression = searchQuerySupport.buildWhereExpression(criteria, customerSchema, customerPropertiesByName, params);

        String jpql = "SELECT i FROM SchemaInstance i WHERE i.schemaDefinition.id = :schemaId AND " + whereExpression;
        var query = entityManager.createQuery(jpql, SchemaInstance.class);
        query.setParameter("schemaId", customerSchema.getId());
        params.forEach(query::setParameter);
        return query.getResultList().size();
    }

    @Test
    void numericComparisonMatchesCustomersWithAQualifyingOrder() {
        SearchCriteria criteria = new PropertyCondition("searchAssocOrders.total", SearchOperator.GT, 400);

        assertThat(countMatchingCustomers(criteria)).isEqualTo(1);
    }

    @Test
    void equalsComparesAssociatedTextPropertiesCaseInsensitively() {
        SearchCriteria criteria = new PropertyCondition("searchAssocOrders.status", SearchOperator.EQ, "paid");

        assertThat(countMatchingCustomers(criteria)).isEqualTo(2);
    }

    @Test
    void containsComparesAssociatedTextPropertiesCaseInsensitively() {
        SearchCriteria criteria = new PropertyCondition("searchAssocOrders.status", SearchOperator.CONTAINS, "PAID");

        assertThat(countMatchingCustomers(criteria)).isEqualTo(2);
    }

    @Test
    void notContainsMatchesCustomersWithAQualifyingOrder() {
        SearchCriteria criteria = new PropertyCondition("searchAssocOrders.status", SearchOperator.NOT_CONTAINS, "paid");

        // Alice (Pending order) and Carol (Pending order); Bob's only order is Paid, Dave has no orders.
        assertThat(countMatchingCustomers(criteria)).isEqualTo(2);
    }

    @Test
    void isKnownRequiresAQualifyingOrderWhereThePropertyIsSet() {
        SearchCriteria criteria = new PropertyCondition("searchAssocOrders.total", SearchOperator.IS_KNOWN, null);

        // Alice and Bob have an order with total set; Carol's only order has no total; Dave has no orders.
        assertThat(countMatchingCustomers(criteria)).isEqualTo(2);
    }

    @Test
    void isNotKnownMatchesNoOrdersAndOrdersMissingTheProperty() {
        SearchCriteria criteria = new PropertyCondition("searchAssocOrders.total", SearchOperator.IS_NOT_KNOWN, null);

        // Carol (order exists, total not set) and Dave (no orders at all).
        assertThat(countMatchingCustomers(criteria)).isEqualTo(2);
    }

    @Test
    void rejectsNavigatingForwardFromTheAssociationsTargetSchema() {
        SearchCriteria criteria = new PropertyCondition("searchAssocOrders.total", SearchOperator.GT, 0);
        Map<String, Object> params = new LinkedHashMap<>();

        assertThatThrownBy(() -> searchQuerySupport.buildWhereExpression(criteria, orderSchema, orderPropertiesByName, params))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("cannot be navigated forward");
    }
}
