package com.ronald.crm.instance.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.instance.web.dto.AssociationDirection;
import com.ronald.crm.instance.web.dto.InstanceAssociationLinkRequest;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.web.dto.SchemaAssociationCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyFormulaDependencyRequest;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises CALCULATED property compute (phase 3) end to end through the real create/update
 * endpoints, including the PROPERTY_VALUE_CHANGED webhook path -- so, like
 * {@code WebhookDispatchIntegrationTest}, this deliberately does NOT use the class-level
 * {@code @Transactional} rollback the other web tests use: a test transaction that never commits
 * would mean the {@code @TransactionalEventListener(phase = AFTER_COMMIT)} webhook listener never
 * fires at all. Every schema/instance/webhook this test creates is cleaned up explicitly.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CalculatedPropertyComputeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private final Deque<Long> webhookIdsToDelete = new ArrayDeque<>();
    private final Deque<String> schemasToDelete = new ArrayDeque<>();

    // Schema delete with cascade=true also removes its instances and associations (see
    // SchemaDefinitionService.delete), so instances created in a test need no separate cleanup.
    @AfterEach
    void cleanUp() throws Exception {
        while (!webhookIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/webhooks/" + webhookIdsToDelete.pop()));
        }
        while (!schemasToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/metadata/schemas/" + schemasToDelete.pop() + "?cascade=true"));
        }
    }

    @Test
    void computesAndRecomputesASameSchemaPropertyDependencyFormula() throws Exception {
        String schema = "calc_deal_test";
        createSchema(schema);
        createProperty(schema, numberProperty("Amount", "amount"));
        createProperty(schema, numberProperty("Discount", "discount"));
        createProperty(schema, new SchemaPropertyCreateRequest(
                "Net Amount", "netAmount", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "prop('amount') - prop('discount')",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "amount", null, null),
                        new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "discount", null, null))));

        long id = createInstance(schema, Map.of("amount", "100", "discount", "20"));
        assertThat(getInstance(schema, id)).contains("\"netAmount\":80");

        updateInstance(schema, id, Map.of("discount", "30"), 0L);
        assertThat(getInstance(schema, id)).contains("\"netAmount\":70");
    }

    @Test
    void computesAnAssociationScalarLookupFormulaAndRecomputesOnTheLinkedInstancesNextUpdate() throws Exception {
        String customerSchema = "calc_customer_test";
        String profileSchema = "calc_profile_test";
        String association = "calc_customer_profile_link";
        createSchema(customerSchema);
        createSchema(profileSchema);
        createProperty(customerSchema, stringProperty("First Name", "firstName"));
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaAssociationCreateRequest(
                                "Calc Customer Profile Link", association, null, null,
                                customerSchema, profileSchema, AssociationCardinality.ONE_TO_ONE, false, "profile", null))))
                .andExpect(status().isCreated());
        createProperty(profileSchema, new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING,
                "assocProp('" + association + "', 'firstName') == null ? 'Guest' : ('Hello ' + assocProp('" + association + "', 'firstName'))",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.ASSOCIATION, null, association, "firstName"))));

        long profileId = createInstance(profileSchema, Map.of());
        assertThat(getInstance(profileSchema, profileId)).contains("\"greeting\":\"Guest\"");

        long customerId = createInstance(customerSchema, Map.of("firstName", "Ada"));
        mockMvc.perform(post("/api/data/" + customerSchema + "/instances/" + customerId + "/associations/" + association)
                        .param("direction", AssociationDirection.FORWARD.name())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(profileId))))
                .andExpect(status().isNoContent());

        // Linking alone doesn't touch the profile instance; a no-op update is what re-triggers compute
        // (phase 4 is what will make the link itself trigger recompute on the far side).
        updateInstance(profileSchema, profileId, Map.of(), 0L);
        assertThat(getInstance(profileSchema, profileId)).contains("\"greeting\":\"Hello Ada\"");
    }

    @Test
    void aCalculatedPropertyNeverDispatchesPropertyValueChanged() throws Exception {
        String schema = "calc_webhook_test";
        createSchema(schema);
        createProperty(schema, numberProperty("Amount", "amount"));
        createProperty(schema, numberProperty("Discount", "discount"));
        createProperty(schema, new SchemaPropertyCreateRequest(
                "Net Amount", "netAmount", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "prop('amount') - prop('discount')",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "amount", null, null),
                        new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "discount", null, null))));

        try (RecordingServer server = new RecordingServer(2)) {
            registerWebhook(WebhookEventType.PROPERTY_VALUE_CHANGED, server.url(), schema);

            long id = createInstance(schema, Map.of("amount", "100", "discount", "20"));
            // Changes both of netAmount's declared dependencies in one update: exactly 2
            // PROPERTY_VALUE_CHANGED events are expected (amount, discount), never a 3rd for netAmount.
            updateInstance(schema, id, Map.of("amount", "150", "discount", "30"), 0L);

            assertThat(server.awaitRequests(2)).isTrue();
            // No positive signal exists for "never arrives", so this allows one grace period for any
            // 3rd dispatch still in flight before asserting it never shows up.
            Thread.sleep(500);
            assertThat(server.bodies()).hasSize(2).noneMatch(body -> body.contains("netAmount"));
        }
    }

    @Test
    void aFormulaReadingAnUndeclaredDependencyFailsInstanceWriteWithAClearErrorInsteadOfCrashing() throws Exception {
        String schema = "calc_undeclared_dep_test";
        createSchema(schema);
        createProperty(schema, numberProperty("Amount", "amount"));
        createProperty(schema, numberProperty("Unit Price", "unit_price"));
        // formulaDependencies is deliberately empty even though the formula reads both properties --
        // only syntax-checked (parsed, not evaluated) at creation time, so this is accepted here and
        // only fails once an instance is actually written.
        createProperty(schema, new SchemaPropertyCreateRequest(
                "Total", "total", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "prop('amount') * prop('unit_price')", List.of()));

        mockMvc.perform(post("/api/data/" + schema + "/instances").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new InstanceCreateRequest(Map.of("amount", "2", "unit_price", "5")))))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message", containsString("total")))
                .andExpect(jsonPath("$.message", containsString("formulaDependencies")));
    }

    private SchemaPropertyCreateRequest numberProperty(String displayName, String internalName) {
        return new SchemaPropertyCreateRequest(displayName, internalName, null, null, PropertyType.NUMBER, null, null, null, null, null, null, null);
    }

    private SchemaPropertyCreateRequest stringProperty(String displayName, String internalName) {
        return new SchemaPropertyCreateRequest(displayName, internalName, null, null, PropertyType.STRING, null, null, null, null, null, null, null);
    }

    private void createSchema(String internalName) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaDefinitionCreateRequest(internalName, internalName, null, null))))
                .andExpect(status().isCreated());
        schemasToDelete.push(internalName);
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

    private void updateInstance(String schemaInternalName, long id, Map<String, Object> properties, long version) throws Exception {
        mockMvc.perform(put("/api/data/" + schemaInternalName + "/instances/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceUpdateRequest(properties, version))))
                .andExpect(status().isOk());
    }

    private String getInstance(String schemaInternalName, long id) throws Exception {
        return mockMvc.perform(get("/api/data/" + schemaInternalName + "/instances/" + id))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private void registerWebhook(WebhookEventType eventType, String url, String schemaInternalName) throws Exception {
        String response = mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new WebhookCreateRequest(eventType, url, schemaInternalName))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        webhookIdsToDelete.push(objectMapper.readTree(response).get("id").asLong());
    }

    /** A throwaway local HTTP server that records every request body it receives. */
    private static final class RecordingServer implements AutoCloseable {
        private final HttpServer server;
        private final List<String> bodies = new ArrayList<>();
        private final CountDownLatch latch;

        RecordingServer(int expectedRequests) throws Exception {
            this.latch = new CountDownLatch(expectedRequests);
            this.server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/hook", exchange -> {
                byte[] bytes = exchange.getRequestBody().readAllBytes();
                synchronized (bodies) {
                    bodies.add(new String(bytes, StandardCharsets.UTF_8));
                }
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
                latch.countDown();
            });
            server.start();
        }

        String url() {
            return "http://localhost:" + server.getAddress().getPort() + "/hook";
        }

        boolean awaitRequests(int count) throws InterruptedException {
            return awaitRequests(count, 5000);
        }

        boolean awaitRequests(int count, long timeoutMillis) throws InterruptedException {
            boolean reached = latch.await(timeoutMillis, TimeUnit.MILLISECONDS);
            synchronized (bodies) {
                return reached && bodies.size() >= count;
            }
        }

        List<String> bodies() {
            synchronized (bodies) {
                return new ArrayList<>(bodies);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
