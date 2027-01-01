package com.ronald.crm.instance.web;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.instance.domain.InstanceAssociation;
import com.ronald.crm.instance.domain.InstancePropertyValue;
import com.ronald.crm.instance.domain.SchemaInstance;
import com.ronald.crm.instance.repository.InstanceAssociationRepository;
import com.ronald.crm.instance.repository.InstancePropertyValueRepository;
import com.ronald.crm.instance.repository.SchemaInstanceRepository;
import com.ronald.crm.instance.web.dto.CompositeCondition;
import com.ronald.crm.instance.web.dto.InstanceSearchRequest;
import com.ronald.crm.instance.web.dto.InstanceSort;
import com.ronald.crm.instance.web.dto.LogicalOperator;
import com.ronald.crm.instance.web.dto.PropertyCondition;
import com.ronald.crm.instance.web.dto.SearchCriteria;
import com.ronald.crm.instance.web.dto.SearchOperator;
import com.ronald.crm.instance.web.dto.SortDirection;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.repository.SchemaAssociationRepository;
import com.ronald.crm.metadata.repository.SchemaDefinitionRepository;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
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
 * the exhaustive per-operator coverage). Fixtures are built by saving JPA entities directly rather than
 * through the create endpoints, since only the search endpoint itself is under test here.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InstanceSearchControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SchemaDefinitionRepository schemaDefinitionRepository;
    @Autowired
    private SchemaPropertyRepository schemaPropertyRepository;
    @Autowired
    private SchemaAssociationRepository schemaAssociationRepository;
    @Autowired
    private SchemaInstanceRepository schemaInstanceRepository;
    @Autowired
    private InstancePropertyValueRepository instancePropertyValueRepository;
    @Autowired
    private InstanceAssociationRepository instanceAssociationRepository;

    @Test
    void searchesByNestedAndOrCriteriaWithPagingAndSorting() throws Exception {
        SchemaDefinition schema = saveSchema("search_ctrl_test");
        SchemaProperty status = saveProperty(schema, "status", PropertyType.STRING);
        SchemaProperty amount = saveProperty(schema, "amount", PropertyType.NUMBER);

        saveInstance(schema, Map.of(status, "Active", amount, "100"));
        saveInstance(schema, Map.of(status, "active", amount, "50"));
        saveInstance(schema, Map.of(status, "Inactive", amount, "10"));

        SearchCriteria criteria = new CompositeCondition(LogicalOperator.OR, List.of(
                new PropertyCondition("status", SearchOperator.EQ, "active"),
                new PropertyCondition("amount", SearchOperator.GT, 90)));
        InstanceSearchRequest request = new InstanceSearchRequest(
                criteria, List.of(new InstanceSort("amount", SortDirection.DESC)), 0, 10);

        mockMvc.perform(post("/api/data/" + schema.getInternalName() + "/instances/search").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].properties.amount", is(100)))
                .andExpect(jsonPath("$.content[1].properties.amount", is(50)));
    }

    @Test
    void rejectsAnUnknownProperty() throws Exception {
        SchemaDefinition schema = saveSchema("search_ctrl_unknown_prop_test");

        InstanceSearchRequest request = new InstanceSearchRequest(
                new PropertyCondition("doesNotExist", SearchOperator.EQ, "x"), null, null, null);

        mockMvc.perform(post("/api/data/" + schema.getInternalName() + "/instances/search").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAPageSizeOverTheConfiguredMaximum() throws Exception {
        SchemaDefinition schema = saveSchema("search_ctrl_max_page_size_test");
        SchemaProperty status = saveProperty(schema, "status", PropertyType.STRING);

        InstanceSearchRequest request = new InstanceSearchRequest(
                new PropertyCondition("status", SearchOperator.IS_KNOWN, null), null, 0, 501);

        mockMvc.perform(post("/api/data/" + schema.getInternalName() + "/instances/search").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("500")));
    }

    @Test
    void searchesByAnAssociatedPropertyViaDottedPath() throws Exception {
        String associationName = "searchCtrlOrders";
        SchemaDefinition customerSchema = saveSchema("search_ctrl_customer_test");
        SchemaProperty name = saveProperty(customerSchema, "name", PropertyType.STRING);
        SchemaDefinition orderSchema = saveSchema("search_ctrl_order_test");
        SchemaProperty total = saveProperty(orderSchema, "total", PropertyType.NUMBER);
        SchemaAssociation association = saveAssociation(associationName, customerSchema, orderSchema);

        SchemaInstance alice = saveInstance(customerSchema, Map.of(name, "Alice"));
        saveInstance(customerSchema, Map.of(name, "Bob"));
        SchemaInstance bigOrder = saveInstance(orderSchema, Map.of(total, "500"));
        saveInstance(orderSchema, Map.of(total, "5"));
        link(association, alice, bigOrder);

        InstanceSearchRequest request = new InstanceSearchRequest(
                new PropertyCondition(associationName + ".total", SearchOperator.GT, 100), null, null, null);

        mockMvc.perform(post("/api/data/" + customerSchema.getInternalName() + "/instances/search").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].properties.name", is("Alice")));
    }

    private SchemaDefinition saveSchema(String internalName) {
        SchemaDefinition schema = new SchemaDefinition();
        schema.setDisplayName(internalName);
        schema.setInternalName(internalName);
        return schemaDefinitionRepository.save(schema);
    }

    private SchemaProperty saveProperty(SchemaDefinition schema, String internalName, PropertyType type) {
        SchemaProperty property = new SchemaProperty();
        property.setSchemaDefinition(schema);
        property.setDisplayName(internalName);
        property.setInternalName(internalName);
        property.setPropertyType(type);
        return schemaPropertyRepository.save(property);
    }

    private SchemaAssociation saveAssociation(String internalName, SchemaDefinition source, SchemaDefinition target) {
        SchemaAssociation association = new SchemaAssociation();
        association.setDisplayName(internalName);
        association.setInternalName(internalName);
        association.setSourceSchema(source);
        association.setTargetSchema(target);
        association.setCardinality(AssociationCardinality.ONE_TO_MANY);
        association.setBidirectional(false);
        association.setForwardLabel("orders");
        return schemaAssociationRepository.save(association);
    }

    private SchemaInstance saveInstance(SchemaDefinition schema, Map<SchemaProperty, String> values) {
        SchemaInstance instance = new SchemaInstance();
        instance.setSchemaDefinition(schema);
        instance = schemaInstanceRepository.save(instance);
        for (Map.Entry<SchemaProperty, String> entry : values.entrySet()) {
            InstancePropertyValue value = new InstancePropertyValue();
            value.setInstance(instance);
            value.setProperty(entry.getKey());
            value.setValue(entry.getValue());
            instancePropertyValueRepository.save(value);
        }
        return instance;
    }

    private void link(SchemaAssociation association, SchemaInstance source, SchemaInstance target) {
        InstanceAssociation link = new InstanceAssociation();
        link.setAssociation(association);
        link.setSourceInstance(source);
        link.setTargetInstance(target);
        instanceAssociationRepository.save(link);
    }
}
