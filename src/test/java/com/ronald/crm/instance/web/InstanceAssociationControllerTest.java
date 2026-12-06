package com.ronald.crm.instance.web;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.instance.web.dto.InstanceAssociationLinkRequest;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.web.dto.SchemaAssociationCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InstanceAssociationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void deletingAnInstanceLinkedByAnAssociationIsRejected() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new SchemaDefinitionCreateRequest("Order", "order_link_del_test", null, null))))
                .andExpect(status().isCreated());

        SchemaAssociationCreateRequest createAssociation = new SchemaAssociationCreateRequest(
                "Customer Orders", "customer_orders_link_del_test", null, null,
                "customer", "order_link_del_test", AssociationCardinality.ONE_TO_MANY, false,
                "orders", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createAssociation)))
                .andExpect(status().isCreated());

        long customerId = createInstance("customer", Map.of("firstName", "Jane", "lastName", "Doe"));
        long orderId = createInstance("order_link_del_test", Map.of());

        mockMvc.perform(post("/api/data/customer/instances/" + customerId
                        + "/associations/customer_orders_link_del_test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(orderId))))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/data/customer/instances/" + customerId))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/data/order_link_del_test/instances/" + orderId))
                .andExpect(status().isConflict());
    }

    @Test
    void linkedInstancesAreReturnedAsAPageThatCanBeSizedAndAdvanced() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new SchemaDefinitionCreateRequest("Tag", "tag_pagination_test", null, null))))
                .andExpect(status().isCreated());

        SchemaAssociationCreateRequest createAssociation = new SchemaAssociationCreateRequest(
                "Customer Tags", "customer_tags_pagination_test", null, null,
                "customer", "tag_pagination_test", AssociationCardinality.MANY_TO_MANY, false,
                "tags", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createAssociation)))
                .andExpect(status().isCreated());

        long customerId = createInstance("customer", Map.of("firstName", "Pat", "lastName", "Patron"));
        for (int i = 0; i < 3; i++) {
            long tagId = createInstance("tag_pagination_test", Map.of());
            mockMvc.perform(post("/api/data/customer/instances/" + customerId
                            + "/associations/customer_tags_pagination_test")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(tagId))))
                    .andExpect(status().isNoContent());
        }

        mockMvc.perform(get("/api/data/customer/instances/" + customerId
                        + "/associations/customer_tags_pagination_test").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.totalElements", is(3)))
                .andExpect(jsonPath("$.totalPages", is(2)));

        mockMvc.perform(get("/api/data/customer/instances/" + customerId
                        + "/associations/customer_tags_pagination_test").param("size", "2").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)));
    }

    @Test
    void deletingASchemaReferencedByAnAssociationIsRejected() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new SchemaDefinitionCreateRequest("Invoice", "invoice_schema_del_test", null, null))))
                .andExpect(status().isCreated());

        SchemaAssociationCreateRequest createAssociation = new SchemaAssociationCreateRequest(
                "Customer Invoices", "customer_invoices_schema_del_test", null, null,
                "customer", "invoice_schema_del_test", AssociationCardinality.ONE_TO_MANY, false,
                "invoices", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createAssociation)))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/api/metadata/schemas/invoice_schema_del_test"))
                .andExpect(status().isConflict());
    }

    /**
     * A self-referencing association's path (schemaInternalName + associationInternalName) can't tell
     * which side the caller means on its own, since source and target are the same schema: an explicit
     * direction query param resolves the ambiguity, and is required when both sides would otherwise match.
     */
    @Test
    void selfReferencingBidirectionalAssociationRequiresExplicitDirection() throws Exception {
        SchemaAssociationCreateRequest createAssociation = new SchemaAssociationCreateRequest(
                "Reports To", "reports_to_self_assoc_test", null, null,
                "customer", "customer", AssociationCardinality.ONE_TO_MANY, true,
                "direct reports", "reports to");
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createAssociation)))
                .andExpect(status().isCreated());

        long manager = createInstance("customer", Map.of("firstName", "Mia", "lastName", "Manager"));
        long report = createInstance("customer", Map.of("firstName", "Rae", "lastName", "Report"));

        // Ambiguous: both "customer" sides of this association match, and no direction was given.
        mockMvc.perform(post("/api/data/customer/instances/" + manager + "/associations/reports_to_self_assoc_test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(report))))
                .andExpect(status().isBadRequest());

        // direction=FORWARD from the manager's path links manager -> report ("direct reports").
        mockMvc.perform(post("/api/data/customer/instances/" + manager + "/associations/reports_to_self_assoc_test")
                        .param("direction", "FORWARD")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(report))))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/data/customer/instances/" + manager + "/associations/reports_to_self_assoc_test")
                        .param("direction", "FORWARD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id", is((int) report)));

        // direction=INVERSE from the report's own path navigates "reports to" back to the manager.
        mockMvc.perform(get("/api/data/customer/instances/" + report + "/associations/reports_to_self_assoc_test")
                        .param("direction", "INVERSE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id", is((int) manager)));

        // Listing without a direction remains ambiguous too.
        mockMvc.perform(get("/api/data/customer/instances/" + manager + "/associations/reports_to_self_assoc_test"))
                .andExpect(status().isBadRequest());
    }

    private long createInstance(String schemaInternalName, Map<String, Object> properties) throws Exception {
        String response = mockMvc.perform(post("/api/data/" + schemaInternalName + "/instances")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceCreateRequest(properties))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("id").asLong();
    }
}
