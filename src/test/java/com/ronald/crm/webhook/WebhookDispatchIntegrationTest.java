package com.ronald.crm.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.PropertyType;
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
import java.util.HashMap;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises the real create/update/delete -> post-commit event -> async dispatch -> HTTP POST path
 * end to end, so it deliberately does NOT use the class-level {@code @Transactional} rollback the
 * other web tests use: a test transaction that never commits would mean the
 * {@code @TransactionalEventListener(phase = AFTER_COMMIT)} listeners never fire at all. Instead,
 * every instance and webhook this test creates is cleaned up explicitly in {@link #cleanUp()}.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WebhookDispatchIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final Deque<Long> instanceIdsToDelete = new ArrayDeque<>();
    private final Deque<Long> webhookIdsToDelete = new ArrayDeque<>();

    @AfterEach
    void cleanUp() throws Exception {
        while (!instanceIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/data/customer/instances/" + instanceIdsToDelete.pop()));
        }
        while (!webhookIdsToDelete.isEmpty()) {
            long id = webhookIdsToDelete.pop();
            mockMvc.perform(delete("/api/webhooks/" + id));
            // A webhook deleted along with its schema leaves its delivery log behind.
            jdbcTemplate.update("delete from webhook_delivery where webhook_id = ?", id);
        }
    }

    @Test
    void creatingAnInstanceDispatchesInstanceCreatedWebhook() throws Exception {
        try (RecordingServer server = new RecordingServer(1)) {
            registerWebhook(WebhookEventType.INSTANCE_CREATED, server.url());

            long instanceId = createCustomer(Map.of("firstName", "Ada", "lastName", "Lovelace"));

            assertThat(server.awaitRequests(1)).isTrue();
            String body = server.firstBody();
            assertThat(body).contains("\"eventType\":\"INSTANCE_CREATED\"");
            assertThat(body).contains("\"instanceId\":" + instanceId);
            assertThat(body).contains("\"schemaInternalName\":\"customer\"");
        }
    }

    @Test
    void updatingAChangedPropertyDispatchesPropertyValueChangedAndInstanceUpdated() throws Exception {
        try (RecordingServer propertyChanged = new RecordingServer(1);
             RecordingServer instanceUpdated = new RecordingServer(1)) {
            registerWebhook(WebhookEventType.PROPERTY_VALUE_CHANGED, propertyChanged.url());
            registerWebhook(WebhookEventType.INSTANCE_UPDATED, instanceUpdated.url());

            long instanceId = createCustomer(Map.of("firstName", "Grace", "lastName", "Hopper"));
            updateCustomer(instanceId, Map.of("lastName", "Murray Hopper"), 0L);

            assertThat(instanceUpdated.awaitRequests(1)).isTrue();
            assertThat(propertyChanged.awaitRequests(1)).isTrue();

            String body = propertyChanged.firstBody();
            assertThat(body).contains("\"eventType\":\"PROPERTY_VALUE_CHANGED\"");
            assertThat(body).contains("\"propertyInternalName\":\"lastName\"");
            assertThat(body).contains("\"oldValue\":\"Hopper\"");
            assertThat(body).contains("\"newValue\":\"Murray Hopper\"");
            assertThat(objectMapper.readTree(body).has("historicalProperties")).isFalse();
            assertThat(objectMapper.readTree(instanceUpdated.firstBody()).get("historicalProperties"))
                    .isEqualTo(objectMapper.readTree("{\"firstName\":\"Grace\",\"lastName\":\"Hopper\"}"));
        }
    }

    @Test
    void updatingWithTheSameValueDoesNotDispatchPropertyValueChanged() throws Exception {
        try (RecordingServer propertyChanged = new RecordingServer(1);
             RecordingServer instanceUpdated = new RecordingServer(1)) {
            registerWebhook(WebhookEventType.PROPERTY_VALUE_CHANGED, propertyChanged.url());
            registerWebhook(WebhookEventType.INSTANCE_UPDATED, instanceUpdated.url());

            long instanceId = createCustomer(Map.of("firstName", "Linus", "lastName", "Torvalds"));
            // Re-sends the same lastName unchanged: INSTANCE_UPDATED must still fire (the instance's
            // version did bump), but PROPERTY_VALUE_CHANGED must not (lastName's value didn't change).
            updateCustomer(instanceId, Map.of("lastName", "Torvalds"), 0L);

            assertThat(instanceUpdated.awaitRequests(1)).isTrue();
            // No positive signal exists for "never arrives", so this allows one grace period for any
            // async dispatch still in flight before asserting nothing showed up.
            assertThat(propertyChanged.awaitRequests(1, 500)).isFalse();
        }
    }

    @Test
    void deletingAnInstanceDispatchesItsLastPropertyValues() throws Exception {
        try (RecordingServer server = new RecordingServer(1)) {
            registerWebhook(WebhookEventType.INSTANCE_DELETED, server.url());
            long instanceId = createCustomer(Map.of("firstName", "Katherine", "lastName", "Coleman", "birthDate", "1918-08-26"));
            updateCustomer(instanceId, Map.of("lastName", "Johnson"), 0L);

            instanceIdsToDelete.remove(instanceId);
            mockMvc.perform(delete("/api/data/customer/instances/" + instanceId)).andExpect(status().isNoContent());

            assertThat(server.awaitRequests(1)).isTrue();
            JsonNode body = objectMapper.readTree(server.firstBody());
            assertThat(body.get("eventType").asString()).isEqualTo("INSTANCE_DELETED");
            assertThat(body.get("schemaInternalName").asString()).isEqualTo("customer");
            assertThat(body.get("instanceId").asLong()).isEqualTo(instanceId);
            assertThat(body.has("occurredAt")).isTrue();
            assertThat(body.get("historicalProperties")).isEqualTo(objectMapper.readTree(
                    "{\"firstName\":\"Katherine\",\"lastName\":\"Johnson\",\"birthDate\":\"1918-08-26\"}"));
        }
    }

    @Test
    void historicalPropertiesMatchTheResponseFromBeforeTheWriteIncludingCalculatedOnes() throws Exception {
        String schema = "webhook_history_test";
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaDefinitionCreateRequest(schema, schema, null, null))))
                .andExpect(status().isCreated());
        try (RecordingServer updated = new RecordingServer(1);
             RecordingServer deleted = new RecordingServer(1)) {
            createProperty(schema, new SchemaPropertyCreateRequest(
                    "Amount", "amount", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));
            createProperty(schema, new SchemaPropertyCreateRequest(
                    "Doubled", "doubled", null, null, PropertyType.CALCULATED, null, null, null, null,
                    PropertyType.NUMBER, "prop('amount') + prop('amount')",
                    List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "amount", null, null))));
            registerWebhook(WebhookEventType.INSTANCE_UPDATED, updated.url(), schema);
            registerWebhook(WebhookEventType.INSTANCE_DELETED, deleted.url(), schema);
            JsonNode created = objectMapper.readTree(mockMvc.perform(post("/api/data/" + schema + "/instances")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new InstanceCreateRequest(Map.of("amount", "12.5")))))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString());
            String url = "/api/data/" + schema + "/instances/" + created.get("id").asLong();
            JsonNode beforeUpdate = getProperties(url);

            mockMvc.perform(put(url).contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new InstanceUpdateRequest(Map.of("amount", "20"), 0L))))
                    .andExpect(status().isOk());
            JsonNode beforeDelete = getProperties(url);
            mockMvc.perform(delete(url)).andExpect(status().isNoContent());

            assertThat(beforeUpdate.get("doubled").asDouble()).isEqualTo(25.0);
            assertThat(beforeDelete.get("doubled").asDouble()).isEqualTo(40.0);
            assertThat(historicalProperties(updated)).isEqualTo(beforeUpdate);
            assertThat(historicalProperties(deleted)).isEqualTo(beforeDelete);
        } finally {
            mockMvc.perform(delete("/api/metadata/schemas/" + schema + "?cascade=true"));
        }
    }

    @Test
    void deletingASchemaDispatchesInstanceDeletedForEachOfItsInstances() throws Exception {
        // More than the dispatch executor can queue (500), so one event per instance would lose some.
        int count = 600;
        String schema = "webhook_schema_delete_test";
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaDefinitionCreateRequest(schema, schema, null, null))))
                .andExpect(status().isCreated());
        try (RecordingServer server = new RecordingServer(count)) {
            createProperty(schema, new SchemaPropertyCreateRequest(
                    "Number", "number", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));
            Map<Long, Integer> numberByInstanceId = new HashMap<>();
            for (int i = 0; i < count; i++) {
                String response = mockMvc.perform(post("/api/data/" + schema + "/instances").contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new InstanceCreateRequest(Map.of("number", String.valueOf(i))))))
                        .andExpect(status().isCreated())
                        .andReturn().getResponse().getContentAsString();
                numberByInstanceId.put(objectMapper.readTree(response).get("id").asLong(), i);
            }
            long webhookId = registerWebhook(WebhookEventType.INSTANCE_DELETED, server.url(), schema);

            mockMvc.perform(delete("/api/metadata/schemas/" + schema + "?cascade=true")).andExpect(status().isNoContent());

            assertThat(server.awaitRequests(count, 30_000)).isTrue();
            Map<Long, Integer> received = new HashMap<>();
            for (String body : server.allBodies()) {
                JsonNode event = objectMapper.readTree(body);
                assertThat(event.get("eventType").asString()).isEqualTo("INSTANCE_DELETED");
                received.put(event.get("instanceId").asLong(), event.get("historicalProperties").get("number").asInt());
            }
            // The webhook was registered for just this schema, so it goes with it, but not before its last events.
            assertThat(received).isEqualTo(numberByInstanceId);
            mockMvc.perform(get("/api/webhooks/" + webhookId)).andExpect(status().isNotFound());
        } finally {
            mockMvc.perform(delete("/api/metadata/schemas/" + schema + "?cascade=true"));
        }
    }

    @Test
    void aDeletedSchemasWebhooksDoNotReceiveEventsOfANewSchemaWithTheSameName() throws Exception {
        String schema = "webhook_schema_reuse_test";
        try (RecordingServer scoped = new RecordingServer(2);
             RecordingServer allSchemas = new RecordingServer(2)) {
            createSchema(schema);
            long scopedId = registerWebhook(WebhookEventType.INSTANCE_CREATED, scoped.url(), schema);
            long allSchemasId = registerWebhook(WebhookEventType.INSTANCE_CREATED, allSchemas.url());
            long customerId = registerWebhook(WebhookEventType.INSTANCE_UPDATED, scoped.url(), "customer");
            createEmptyInstance(schema);
            mockMvc.perform(delete("/api/metadata/schemas/" + schema)).andExpect(status().isConflict());
            mockMvc.perform(get("/api/webhooks/" + scopedId)).andExpect(status().isOk());

            mockMvc.perform(delete("/api/metadata/schemas/" + schema + "?cascade=true")).andExpect(status().isNoContent());
            mockMvc.perform(get("/api/webhooks/" + scopedId)).andExpect(status().isNotFound());
            mockMvc.perform(get("/api/webhooks/" + allSchemasId)).andExpect(status().isOk());
            mockMvc.perform(get("/api/webhooks/" + customerId)).andExpect(status().isOk());

            createSchema(schema);
            createEmptyInstance(schema);
            assertThat(allSchemas.awaitRequests(2)).isTrue();
            // Grace period for a wrong second request still in flight.
            assertThat(scoped.awaitRequests(2, 500)).isFalse();
            assertThat(scoped.allBodies()).hasSize(1);
        } finally {
            mockMvc.perform(delete("/api/metadata/schemas/" + schema + "?cascade=true"));
        }
    }

    @Test
    void aWebhookScopedToTheMatchingSchemaReceivesTheEvent() throws Exception {
        try (RecordingServer server = new RecordingServer(1)) {
            registerWebhook(WebhookEventType.INSTANCE_CREATED, server.url(), "customer");

            createCustomer(Map.of("firstName", "Annie", "lastName", "Easley"));

            assertThat(server.awaitRequests(1)).isTrue();
            assertThat(server.firstBody()).contains("\"schemaInternalName\":\"customer\"");
        }
    }

    @Test
    void aWebhookScopedToAnotherSchemaDoesNotReceiveTheEvent() throws Exception {
        String otherSchema = "webhook_scope_test_schema";
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new SchemaDefinitionCreateRequest("Webhook Scope Test", otherSchema, null, null))))
                .andExpect(status().isCreated());
        try (RecordingServer server = new RecordingServer(1)) {
            registerWebhook(WebhookEventType.INSTANCE_CREATED, server.url(), otherSchema);

            createCustomer(Map.of("firstName", "Mary", "lastName", "Jackson"));

            // No positive signal exists for "never arrives", so this allows one grace period for any
            // async dispatch still in flight before asserting nothing showed up.
            assertThat(server.awaitRequests(1, 500)).isFalse();
        } finally {
            mockMvc.perform(delete("/api/metadata/schemas/" + otherSchema));
        }
    }

    @Test
    void anUnreachableSubscriberUrlDoesNotFailTheInstanceRequest() throws Exception {
        // Port 1 is a reserved, never-listening port: the POST fails fast with "connection refused"
        // on the background dispatch thread, which must never surface back to the caller.
        registerWebhook(WebhookEventType.INSTANCE_CREATED, "http://127.0.0.1:1/unreachable");
        createCustomer(Map.of("firstName", "Margaret", "lastName", "Hamilton"));
    }

    private long createCustomer(Map<String, Object> properties) throws Exception {
        String response = mockMvc.perform(post("/api/data/customer/instances").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceCreateRequest(properties))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();
        instanceIdsToDelete.push(id);
        return id;
    }

    private void createSchema(String schema) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaDefinitionCreateRequest(schema, schema, null, null))))
                .andExpect(status().isCreated());
    }

    private void createEmptyInstance(String schema) throws Exception {
        mockMvc.perform(post("/api/data/" + schema + "/instances").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceCreateRequest(Map.of()))))
                .andExpect(status().isCreated());
    }

    private JsonNode getProperties(String instanceUrl) throws Exception {
        return objectMapper.readTree(mockMvc.perform(get(instanceUrl)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("properties");
    }

    private JsonNode historicalProperties(RecordingServer server) throws Exception {
        assertThat(server.awaitRequests(1)).isTrue();
        return objectMapper.readTree(server.firstBody()).get("historicalProperties");
    }

    private void createProperty(String schema, SchemaPropertyCreateRequest request) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas/" + schema + "/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());
    }

    private void updateCustomer(long instanceId, Map<String, Object> properties, long version) throws Exception {
        mockMvc.perform(put("/api/data/customer/instances/" + instanceId).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceUpdateRequest(properties, version))))
                .andExpect(status().isOk());
    }

    private long registerWebhook(WebhookEventType eventType, String url) throws Exception {
        return registerWebhook(eventType, url, null);
    }

    private long registerWebhook(WebhookEventType eventType, String url, String schemaInternalName) throws Exception {
        String response = mockMvc.perform(post("/api/webhooks").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new WebhookCreateRequest(eventType, url, schemaInternalName))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();
        webhookIdsToDelete.push(id);
        return id;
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

        List<String> allBodies() {
            synchronized (bodies) {
                return List.copyOf(bodies);
            }
        }

        String firstBody() {
            synchronized (bodies) {
                return bodies.get(0);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
