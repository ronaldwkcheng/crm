package com.ronald.crm.instance.web;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.instance.web.dto.CompositeCondition;
import com.ronald.crm.instance.web.dto.InstanceAssociationLinkRequest;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceSearchRequest;
import com.ronald.crm.instance.web.dto.InstanceSort;
import com.ronald.crm.instance.web.dto.LogicalOperator;
import com.ronald.crm.instance.web.dto.PropertyCondition;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import com.ronald.crm.instance.web.dto.SearchOperator;
import com.ronald.crm.instance.web.dto.SortDirection;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.web.dto.SchemaAssociationCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Phase 4 end to end: {@code POST .../instances/search}, exercised through real HTTP with the app's real
 * ObjectMapper, so the polymorphic {@code SearchCriteria} JSON wiring is proven over the wire and not just
 * at the unit/service level (see {@code SearchCriteriaSerializationTest},
 * {@code InstanceSearchQuerySupportTest} and {@code InstanceSearchQuerySupportAssociatedPropertyTest} for
 * the exhaustive per-operator coverage).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InstanceSearchControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void searchesByNestedAndOrCriteriaWithPagingAndSorting() throws Exception {
        String schema = "search_ctrl_test";
        createSchema(schema);
        createProperty(schema, new SchemaPropertyCreateRequest(
                "Status", "status", null, null, PropertyType.STRING, null, null, null, null, null, null, null));
        createProperty(schema, new SchemaPropertyCreateRequest(
                "Amount", "amount", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));

        createInstance(schema, Map.of("status", "Active", "amount", 100));
        createInstance(schema, Map.of("status", "active", "amount", 50));
        createInstance(schema, Map.of("status", "Inactive", "amount", 10));

        SearchCriteria criteria = new CompositeCondition(LogicalOperator.OR, List.of(
                new PropertyCondition("status", SearchOperator.EQ, "active"),
                new PropertyCondition("amount", SearchOperator.GT, 90)));
        InstanceSearchRequest request = new InstanceSearchRequest(
                criteria, List.of(new InstanceSort("amount", SortDirection.DESC)), 0, 10);

        mockMvc.perform(post("/api/data/" + schema + "/instances/search").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].properties.amount", is(100)))
                .andExpect(jsonPath("$.content[1].properties.amount", is(50)));
    }

    @Test
    void rejectsAnUnknownProperty() throws Exception {
        String schema = "search_ctrl_unknown_prop_test";
        createSchema(schema);

        InstanceSearchRequest request = new InstanceSearchRequest(
                new PropertyCondition("doesNotExist", SearchOperator.EQ, "x"), null, null, null);

        mockMvc.perform(post("/api/data/" + schema + "/instances/search").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchesByAnAssociatedPropertyViaDottedPath() throws Exception {
        String customerSchema = "search_ctrl_customer_test";
        String orderSchema = "search_ctrl_order_test";
        String association = "searchCtrlOrders";

        createSchema(customerSchema);
        createProperty(customerSchema, new SchemaPropertyCreateRequest(
                "Name", "name", null, null, PropertyType.STRING, null, null, null, null, null, null, null));
        createSchema(orderSchema);
        createProperty(orderSchema, new SchemaPropertyCreateRequest(
                "Total", "total", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));

        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaAssociationCreateRequest(
                                "Search Ctrl Orders", association, null, null, customerSchema, orderSchema,
                                AssociationCardinality.ONE_TO_MANY, false, "orders", null))))
                .andExpect(status().isCreated());

        long alice = createInstance(customerSchema, Map.of("name", "Alice"));
        createInstance(customerSchema, Map.of("name", "Bob"));
        long bigOrder = createInstance(orderSchema, Map.of("total", 500));
        createInstance(orderSchema, Map.of("total", 5));

        mockMvc.perform(post("/api/data/" + customerSchema + "/instances/" + alice
                        + "/associations/" + association).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(bigOrder))))
                .andExpect(status().isNoContent());

        InstanceSearchRequest request = new InstanceSearchRequest(
                new PropertyCondition(association + ".total", SearchOperator.GT, 100), null, null, null);

        mockMvc.perform(post("/api/data/" + customerSchema + "/instances/search").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].properties.name", is("Alice")));
    }

    private void createSchema(String internalName) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new SchemaDefinitionCreateRequest(internalName, internalName, null, null))))
                .andExpect(status().isCreated());
    }

    private void createProperty(String schemaInternalName, SchemaPropertyCreateRequest request) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas/" + schemaInternalName + "/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());
    }

    private long createInstance(String schemaInternalName, Map<String, Object> properties) throws Exception {
        String response = mockMvc.perform(post("/api/data/" + schemaInternalName + "/instances").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceCreateRequest(properties))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("id").asLong();
    }
}
