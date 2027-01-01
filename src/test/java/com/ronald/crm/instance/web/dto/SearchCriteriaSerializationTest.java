package com.ronald.crm.instance.web.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link SearchCriteria} is a sealed interface deserialized polymorphically (see its {@code @JsonTypeInfo}):
 * these tests exist specifically to prove that wiring round-trips correctly for both node kinds, nested,
 * before anything is built on top of it.
 */
@SpringBootTest
class SearchCriteriaSerializationTest {

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void roundTripsAPropertyConditionOnTheInstanceItself() {
        SearchCriteria criteria = new PropertyCondition(null, null, "email", SearchOperator.EQ, "jane@example.com");

        String json = objectMapper.writeValueAsString(criteria);
        SearchCriteria back = objectMapper.readValue(json, SearchCriteria.class);

        assertThat(back).isEqualTo(criteria);
    }

    @Test
    void roundTripsAnAssociatedPropertyCondition() {
        SearchCriteria criteria =
                new PropertyCondition("orders", AssociationDirection.FORWARD, "total", SearchOperator.GT, "100");

        String json = objectMapper.writeValueAsString(criteria);
        SearchCriteria back = objectMapper.readValue(json, SearchCriteria.class);

        assertThat(back).isEqualTo(criteria);
    }

    @Test
    void roundTripsAConditionWithNoValue() {
        SearchCriteria criteria = new PropertyCondition(null, null, "middleName", SearchOperator.IS_NOT_KNOWN, null);

        String json = objectMapper.writeValueAsString(criteria);
        SearchCriteria back = objectMapper.readValue(json, SearchCriteria.class);

        assertThat(back).isEqualTo(criteria);
    }

    @Test
    void roundTripsANestedAndOrNotTree() {
        SearchCriteria criteria = new CompositeCondition(LogicalOperator.AND, List.of(
                new PropertyCondition(null, null, "status", SearchOperator.EQ, "ACTIVE"),
                new CompositeCondition(LogicalOperator.NOT, List.of(
                        new CompositeCondition(LogicalOperator.OR, List.of(
                                new PropertyCondition(null, null, "region", SearchOperator.EQ, "EU"),
                                new PropertyCondition("orders", AssociationDirection.FORWARD, "total",
                                        SearchOperator.GTE, "1000")))))));

        String json = objectMapper.writeValueAsString(criteria);
        SearchCriteria back = objectMapper.readValue(json, SearchCriteria.class);

        assertThat(back).isEqualTo(criteria);
    }

    @Test
    void roundTripsThroughInstanceSearchRequest() {
        InstanceSearchRequest request = new InstanceSearchRequest(
                new PropertyCondition(null, null, "email", SearchOperator.CONTAINS, "example.com"),
                List.of(new InstanceSort("lastName", SortDirection.ASC)),
                0,
                20);

        String json = objectMapper.writeValueAsString(request);
        InstanceSearchRequest back = objectMapper.readValue(json, InstanceSearchRequest.class);

        assertThat(back).isEqualTo(request);
    }
}
