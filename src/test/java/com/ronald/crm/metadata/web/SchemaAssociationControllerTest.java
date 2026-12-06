package com.ronald.crm.metadata.web;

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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SchemaAssociationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void createsAssociationWithDirectionalLabels() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest("Order", "order_assoc_test", null, null))));

        SchemaAssociationCreateRequest create = new SchemaAssociationCreateRequest(
                "Customer Orders", "customer_orders_assoc_test", null, null,
                "customer", "order_assoc_test", AssociationCardinality.ONE_TO_MANY, true,
                "orders", "is ordered by");

        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.forwardLabel", is("orders")))
                .andExpect(jsonPath("$.inverseLabel", is("is ordered by")));

        mockMvc.perform(get("/api/metadata/associations/customer_orders_assoc_test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.forwardLabel", is("orders")))
                .andExpect(jsonPath("$.inverseLabel", is("is ordered by")));
    }

    @Test
    void unidirectionalAssociationDoesNotRequireInverseLabel() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest("Note", "note_assoc_test", null, null))));

        SchemaAssociationCreateRequest create = new SchemaAssociationCreateRequest(
                "Customer Notes", "customer_notes_assoc_test", null, null,
                "customer", "note_assoc_test", AssociationCardinality.ONE_TO_MANY, false,
                "has notes", null);

        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.forwardLabel", is("has notes")))
                .andExpect(jsonPath("$.inverseLabel").doesNotExist());
    }

    @Test
    void bidirectionalAssociationWithoutInverseLabelIsRejected() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest("Task", "task_assoc_test", null, null))));

        SchemaAssociationCreateRequest create = new SchemaAssociationCreateRequest(
                "Customer Tasks", "customer_tasks_assoc_test", null, null,
                "customer", "task_assoc_test", AssociationCardinality.ONE_TO_MANY, true,
                "has tasks", null);

        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletingAnAssociationWithLinksIsRejectedByDefault() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest("Ticket", "ticket_cascade_test", null, null))));

        SchemaAssociationCreateRequest create = new SchemaAssociationCreateRequest(
                "Customer Tickets", "customer_tickets_cascade_test", null, null,
                "customer", "ticket_cascade_test", AssociationCardinality.ONE_TO_MANY, false,
                "tickets", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated());

        long customerId = createInstance("customer", Map.of("firstName", "Sam", "lastName", "Support"));
        long ticketId = createInstance("ticket_cascade_test", Map.of());
        mockMvc.perform(post("/api/data/customer/instances/" + customerId + "/associations/customer_tickets_cascade_test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(ticketId))))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/metadata/associations/customer_tickets_cascade_test"))
                .andExpect(status().isConflict());
    }

    @Test
    void cascadeDeletingAnAssociationRemovesItsLinksFirst() throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest("Shipment", "shipment_cascade_test", null, null))));

        SchemaAssociationCreateRequest create = new SchemaAssociationCreateRequest(
                "Customer Shipments", "customer_shipments_cascade_test", null, null,
                "customer", "shipment_cascade_test", AssociationCardinality.ONE_TO_MANY, false,
                "shipments", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated());

        long customerId = createInstance("customer", Map.of("firstName", "Lee", "lastName", "Logistics"));
        long shipmentId = createInstance("shipment_cascade_test", Map.of());
        mockMvc.perform(post("/api/data/customer/instances/" + customerId + "/associations/customer_shipments_cascade_test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(shipmentId))))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/metadata/associations/customer_shipments_cascade_test").param("cascade", "true"))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/metadata/associations/customer_shipments_cascade_test"))
                .andExpect(status().isNotFound());
        // The link row is gone too, so the previously-linked instances can now be deleted individually.
        mockMvc.perform(delete("/api/data/customer/instances/" + customerId)).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/data/shipment_cascade_test/instances/" + shipmentId)).andExpect(status().isNoContent());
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
