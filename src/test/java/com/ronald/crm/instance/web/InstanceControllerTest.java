package com.ronald.crm.instance.web;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.ObjectMapper;
import com.ronald.crm.instance.web.dto.InstanceAssociationLinkRequest;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.web.dto.SchemaAssociationCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InstanceControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void createGetUpdateAndDeleteCustomerInstance() throws Exception {
        InstanceCreateRequest create = new InstanceCreateRequest(Map.of(
                "firstName", "Jane",
                "lastName", "Doe",
                "email", "jane.doe@example.com"));

        String response = mockMvc.perform(post("/api/data/customer/instances").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.properties.firstName", is("Jane")))
                .andReturn().getResponse().getContentAsString();

        long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(get("/api/data/customer/instances/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.properties.lastName", is("Doe")));

        InstanceUpdateRequest update = new InstanceUpdateRequest(Map.of("lastName", "Smith"), 0L);
        mockMvc.perform(put("/api/data/customer/instances/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.properties.lastName", is("Smith")))
                .andExpect(jsonPath("$.properties.firstName", is("Jane")))
                .andExpect(jsonPath("$.version", is(1)));

        mockMvc.perform(delete("/api/data/customer/instances/" + id))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/data/customer/instances/" + id))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsUnknownPropertyWithBadRequest() throws Exception {
        InstanceCreateRequest create = new InstanceCreateRequest(Map.of("notAProperty", "value"));

        mockMvc.perform(post("/api/data/customer/instances").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void batchCreateReportsPartialSuccessWithoutFailingTheWholeBatch() throws Exception {
        InstanceCreateRequest valid = new InstanceCreateRequest(Map.of("firstName", "Alice", "lastName", "Wonder"));
        InstanceCreateRequest invalid = new InstanceCreateRequest(Map.of("notAProperty", "x"));

        mockMvc.perform(post("/api/data/customer/instances/batch/create").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(List.of(valid, invalid))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.successCount", is(1)))
                .andExpect(jsonPath("$.errorCount", is(1)));
    }

    @Test
    void deletingAnInstanceWithLinksIsRejectedByDefault() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest("Invoice", "invoice_cascade_instance_test", null, null))));

        SchemaAssociationCreateRequest association = new SchemaAssociationCreateRequest(
                "Customer Invoices", "customer_invoices_cascade_instance_test", null, null,
                "customer", "invoice_cascade_instance_test", AssociationCardinality.ONE_TO_MANY, false,
                "invoices", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(association)))
                .andExpect(status().isCreated());

        long customerId = createInstance("customer", Map.of("firstName", "Ivy", "lastName", "Invoicing"));
        long invoiceId = createInstance("invoice_cascade_instance_test", Map.of());
        mockMvc.perform(post("/api/data/customer/instances/" + customerId
                        + "/associations/customer_invoices_cascade_instance_test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(invoiceId))))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/data/customer/instances/" + customerId))
                .andExpect(status().isConflict());
    }

    @Test
    void cascadeDeletingAnInstanceRemovesItsAssociationLinksFirst() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest("Quote", "quote_cascade_instance_test", null, null))));

        SchemaAssociationCreateRequest association = new SchemaAssociationCreateRequest(
                "Customer Quotes", "customer_quotes_cascade_instance_test", null, null,
                "customer", "quote_cascade_instance_test", AssociationCardinality.ONE_TO_MANY, false,
                "quotes", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(association)))
                .andExpect(status().isCreated());

        long customerId = createInstance("customer", Map.of("firstName", "Quinn", "lastName", "Quoting"));
        long quoteId = createInstance("quote_cascade_instance_test", Map.of());
        mockMvc.perform(post("/api/data/customer/instances/" + customerId
                        + "/associations/customer_quotes_cascade_instance_test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(quoteId))))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/data/customer/instances/" + customerId).param("cascade", "true"))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/data/customer/instances/" + customerId))
                .andExpect(status().isNotFound());
        // The link row is gone too, so the still-linked quote can now be deleted on its own.
        mockMvc.perform(delete("/api/data/quote_cascade_instance_test/instances/" + quoteId))
                .andExpect(status().isNoContent());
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
