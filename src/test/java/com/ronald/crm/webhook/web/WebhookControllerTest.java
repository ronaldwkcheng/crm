package com.ronald.crm.webhook.web;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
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
class WebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void registersAWebhookAndReturnsItOnGetAndList() throws Exception {
        WebhookCreateRequest create = new WebhookCreateRequest(
                WebhookEventType.INSTANCE_CREATED, "https://example.com/hooks/instance-created", null);

        String response = mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventType", is("INSTANCE_CREATED")))
                .andExpect(jsonPath("$.url", is("https://example.com/hooks/instance-created")))
                .andExpect(jsonPath("$.schemaInternalName").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(get("/api/webhooks/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventType", is("INSTANCE_CREATED")));

        mockMvc.perform(get("/api/webhooks").param("eventType", "INSTANCE_CREATED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id", is((int) id)));
    }

    @Test
    void rejectsNonHttpUrl() throws Exception {
        WebhookCreateRequest create = new WebhookCreateRequest(WebhookEventType.INSTANCE_DELETED, "not-a-url", null);

        mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsDuplicateRegistrationOfSameTypeUrlAndSchema() throws Exception {
        WebhookCreateRequest create = new WebhookCreateRequest(
                WebhookEventType.PROPERTY_VALUE_CHANGED, "https://example.com/hooks/prop-changed", null);

        mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isConflict());
    }

    @Test
    void deletingAWebhookRemovesIt() throws Exception {
        WebhookCreateRequest create = new WebhookCreateRequest(
                WebhookEventType.INSTANCE_UPDATED, "https://example.com/hooks/instance-updated", null);

        String response = mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(delete("/api/webhooks/" + id)).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/webhooks/" + id)).andExpect(status().isNotFound());
    }

    @Test
    void registersASchemaScopedWebhookAndFiltersListByIt() throws Exception {
        WebhookCreateRequest create = new WebhookCreateRequest(
                WebhookEventType.INSTANCE_CREATED, "https://example.com/hooks/customer-created", "customer");

        String response = mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.schemaInternalName", is("customer")))
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(get("/api/webhooks").param("schemaInternalName", "customer"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id", is((int) id)));
    }

    @Test
    void rejectsRegistrationForAnUnknownSchema() throws Exception {
        WebhookCreateRequest create = new WebhookCreateRequest(
                WebhookEventType.INSTANCE_CREATED, "https://example.com/hooks/unknown-schema", "no_such_schema");

        mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isNotFound());
    }

    @Test
    void allowsTheSameTypeAndUrlRegisteredForDifferentSchemas() throws Exception {
        WebhookCreateRequest global = new WebhookCreateRequest(
                WebhookEventType.INSTANCE_DELETED, "https://example.com/hooks/shared", null);
        WebhookCreateRequest scoped = new WebhookCreateRequest(
                WebhookEventType.INSTANCE_DELETED, "https://example.com/hooks/shared", "customer");

        mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(global)))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(scoped)))
                .andExpect(status().isCreated());
    }
}
