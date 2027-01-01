package com.ronald.crm.instance.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises CALCULATED property async cross-instance recompute (phase 4): a far-side property
 * change, after commit, should recompute whatever instance depends on it across a declared 1:1
 * association -- without that instance ever being written to directly. Also exercises recompute
 * triggered by the association link itself being created or removed, not just a far-side property
 * edit. Not {@code @Transactional}, like {@code CalculatedPropertyComputeIntegrationTest}, since
 * recompute is driven by an {@code AFTER_COMMIT} listener that a rolled-back test transaction would
 * never trigger.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CalculatedPropertyRecomputeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private final Deque<Long> webhookIdsToDelete = new ArrayDeque<>();
    private final Deque<String> schemasToDelete = new ArrayDeque<>();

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
    void recomputesTheDependentInstanceWhenTheFarSidePropertyChangesAndNeverDispatchesAWebhookForIt() throws Exception {
        String customerSchema = "calc_recompute_customer_test";
        String profileSchema = "calc_recompute_profile_test";
        String association = "calc_recompute_customer_profile_link";
        createSchema(customerSchema);
        createSchema(profileSchema);
        createProperty(customerSchema, stringProperty("First Name", "firstName"));
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaAssociationCreateRequest(
                                "Calc Recompute Customer Profile Link", association, null, null,
                                customerSchema, profileSchema, AssociationCardinality.ONE_TO_ONE, false, "profile", null))))
                .andExpect(status().isCreated());
        createProperty(profileSchema, new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING,
                "assocProp('" + association + "', 'firstName') == null ? 'Guest' : ('Hello ' + assocProp('" + association + "', 'firstName'))",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.ASSOCIATION, null, association, "firstName"))));

        try (RecordingServer server = new RecordingServer()) {
            registerWebhook(WebhookEventType.PROPERTY_VALUE_CHANGED, server.url(), profileSchema);

            long customerId = createInstance(customerSchema, Map.of("firstName", "Ada"));
            long profileId = createInstance(profileSchema, Map.of());
            assertThat(getInstance(profileSchema, profileId)).contains("\"greeting\":\"Guest\"");

            mockMvc.perform(post("/api/data/" + customerSchema + "/instances/" + customerId + "/associations/" + association)
                            .param("direction", AssociationDirection.FORWARD.name())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(profileId))))
                    .andExpect(status().isNoContent());
            // Linking alone, with no property write on either instance, must still recompute: that's
            // the gap this phase closes.
            String afterLink = pollUntilContains(profileSchema, profileId, "\"greeting\":\"Hello Ada\"", 5000);
            assertThat(afterLink).contains("\"greeting\":\"Hello Ada\"");

            updateInstance(customerSchema, customerId, Map.of("firstName", "Grace"), 0L);

            String recomputed = pollUntilContains(profileSchema, profileId, "\"greeting\":\"Hello Grace\"", 5000);
            assertThat(recomputed).contains("\"greeting\":\"Hello Grace\"");

            // The async recompute must never fire PROPERTY_VALUE_CHANGED for the profile instance --
            // this webhook, scoped to profileSchema, should never receive anything at all, since
            // "greeting" is its only property and it's CALCULATED.
            assertThat(server.bodies()).isEmpty();
        }
    }

    @Test
    void recomputesTheDependentInstanceBackToUnlinkedWhenTheAssociationIsRemoved() throws Exception {
        String customerSchema = "calc_recompute_unlink_customer_test";
        String profileSchema = "calc_recompute_unlink_profile_test";
        String association = "calc_recompute_unlink_link";
        createSchema(customerSchema);
        createSchema(profileSchema);
        createProperty(customerSchema, stringProperty("First Name", "firstName"));
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaAssociationCreateRequest(
                                "Calc Recompute Unlink Link", association, null, null,
                                customerSchema, profileSchema, AssociationCardinality.ONE_TO_ONE, false, "profile", null))))
                .andExpect(status().isCreated());
        createProperty(profileSchema, new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING,
                "assocProp('" + association + "', 'firstName') == null ? 'Guest' : ('Hello ' + assocProp('" + association + "', 'firstName'))",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.ASSOCIATION, null, association, "firstName"))));

        long customerId = createInstance(customerSchema, Map.of("firstName", "Ada"));
        long profileId = createInstance(profileSchema, Map.of());
        linkInstances(customerSchema, customerId, association, profileId);
        String afterLink = pollUntilContains(profileSchema, profileId, "\"greeting\":\"Hello Ada\"", 5000);
        assertThat(afterLink).contains("\"greeting\":\"Hello Ada\"");

        mockMvc.perform(delete("/api/data/" + customerSchema + "/instances/" + customerId + "/associations/" + association + "/" + profileId)
                        .param("direction", AssociationDirection.FORWARD.name()))
                .andExpect(status().isNoContent());

        // Unlinking alone, with no property write on either instance, must recompute back to the
        // unlinked formula result -- the same gap this phase closes, for removal instead of creation.
        String afterUnlink = pollUntilContains(profileSchema, profileId, "\"greeting\":\"Guest\"", 5000);
        assertThat(afterUnlink).contains("\"greeting\":\"Guest\"");
    }

    @Test
    void oneDependentFailingDuringAsyncRecomputeDoesNotPreventOthersFromRecomputing() throws Exception {
        String customerSchema = "calc_recompute_fanout_customer_test";
        String badProfileSchema = "calc_recompute_fanout_bad_test";
        String goodProfileSchema = "calc_recompute_fanout_good_test";
        String badAssociation = "calc_recompute_fanout_bad_link";
        String goodAssociation = "calc_recompute_fanout_good_link";
        createSchema(customerSchema);
        createSchema(badProfileSchema);
        createSchema(goodProfileSchema);
        createProperty(customerSchema, stringProperty("First Name", "firstName"));

        // Created first so its SchemaPropertyFormulaDependency row sorts first and is recomputed
        // first in the listener's loop -- the ordering that actually exercises fault isolation,
        // since the old code aborted the whole loop on its first failing dependent.
        linkAssociation(customerSchema, badProfileSchema, badAssociation);
        createProperty(badProfileSchema, new SchemaPropertyCreateRequest(
                "Greeting Bad", "greetingBad", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING,
                // Only throws once assocProp(...) is non-null (i.e. once actually linked and recomputed
                // with a real value) -- calling noSuchMethod() on a String fails at evaluation, not at
                // the property's own creation-time parse check, and not at the badProfile instance's own
                // creation (still unlinked, so assocProp(...) is null there).
                "assocProp('" + badAssociation + "', 'firstName') == null ? 'Guest' : assocProp('"
                        + badAssociation + "', 'firstName').noSuchMethod()",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.ASSOCIATION, null, badAssociation, "firstName"))));

        linkAssociation(customerSchema, goodProfileSchema, goodAssociation);
        createProperty(goodProfileSchema, new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING,
                "assocProp('" + goodAssociation + "', 'firstName') == null ? 'Guest' : ('Hello ' + assocProp('"
                        + goodAssociation + "', 'firstName'))",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.ASSOCIATION, null, goodAssociation, "firstName"))));

        long customerId = createInstance(customerSchema, Map.of("firstName", "Ada"));
        long badProfileId = createInstance(badProfileSchema, Map.of());
        long goodProfileId = createInstance(goodProfileSchema, Map.of());
        linkInstances(customerSchema, customerId, badAssociation, badProfileId);
        linkInstances(customerSchema, customerId, goodAssociation, goodProfileId);

        updateInstance(customerSchema, customerId, Map.of("firstName", "Grace"), 0L);

        // The good dependent must still recompute even though the bad one, reached first in the same
        // event's loop, throws during evaluation.
        String recomputed = pollUntilContains(goodProfileSchema, goodProfileId, "\"greeting\":\"Hello Grace\"", 5000);
        assertThat(recomputed).contains("\"greeting\":\"Hello Grace\"");
    }

    private void linkAssociation(String sourceSchema, String targetSchema, String associationInternalName) throws Exception {
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SchemaAssociationCreateRequest(
                                associationInternalName, associationInternalName, null, null,
                                sourceSchema, targetSchema, AssociationCardinality.ONE_TO_ONE, false, "profile", null))))
                .andExpect(status().isCreated());
    }

    private void linkInstances(String schemaInternalName, long instanceId, String associationInternalName, long targetId) throws Exception {
        mockMvc.perform(post("/api/data/" + schemaInternalName + "/instances/" + instanceId + "/associations/" + associationInternalName)
                        .param("direction", AssociationDirection.FORWARD.name())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceAssociationLinkRequest(targetId))))
                .andExpect(status().isNoContent());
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

    /** Polls the instance's GET response until it contains {@code expectedFragment} or the timeout elapses. */
    private String pollUntilContains(String schemaInternalName, long id, String expectedFragment, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        String last = getInstance(schemaInternalName, id);
        while (!last.contains(expectedFragment) && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
            last = getInstance(schemaInternalName, id);
        }
        return last;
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
        private final List<String> bodies = new java.util.ArrayList<>();

        RecordingServer() throws Exception {
            this.server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/hook", exchange -> {
                byte[] bytes = exchange.getRequestBody().readAllBytes();
                synchronized (bodies) {
                    bodies.add(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                }
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
        }

        String url() {
            return "http://localhost:" + server.getAddress().getPort() + "/hook";
        }

        List<String> bodies() {
            synchronized (bodies) {
                return new java.util.ArrayList<>(bodies);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
