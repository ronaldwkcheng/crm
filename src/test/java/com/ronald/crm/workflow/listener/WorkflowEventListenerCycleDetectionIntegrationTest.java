package com.ronald.crm.workflow.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.workflow.domain.WorkflowActionType;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.web.dto.WorkflowActionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Proves cycle detection -- not just the depth cap -- is what stops a workflow cycle. Both guards
 * log a {@code WARN} when they truncate a chain, so this attaches a Logback {@link ListAppender} to
 * {@link WorkflowEventListener}'s logger and asserts a "cycle detection" warning was logged while no
 * "max-chain-depth" warning was: with {@code max-chain-depth} pinned well above the two real hops this
 * cycle takes to detect, the depth cap alone would never have stopped it in time, so if it only logged
 * the depth-cap warning (or neither), cycle detection would not actually be working. Final property
 * values alone can't prove this: both of this cycle's actions always write the same literal value no
 * matter how many times they run, so the end state looks identical whether cycle detection stopped the
 * chain after one lap or it ran several more laps before the depth cap finally caught it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "crm.workflow.max-chain-depth=5")
class WorkflowEventListenerCycleDetectionIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private final Deque<Long> workflowIdsToDelete = new ArrayDeque<>();
    private final Deque<String> schemasToDelete = new ArrayDeque<>();

    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void attachLogCapture() {
        logAppender = new ListAppender<>();
        logAppender.start();
        ((Logger) LoggerFactory.getLogger(WorkflowEventListener.class)).addAppender(logAppender);
    }

    @AfterEach
    void detachLogCaptureAndCleanUp() throws Exception {
        ((Logger) LoggerFactory.getLogger(WorkflowEventListener.class)).detachAppender(logAppender);
        while (!workflowIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/workflows/" + workflowIdsToDelete.pop()));
        }
        while (!schemasToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/metadata/schemas/" + schemasToDelete.pop() + "?cascade=true"));
        }
    }

    @Test
    void aTwoWorkflowCycleIsStoppedByCycleDetectionNotTheDepthCap() throws Exception {
        String schema = "wf_cycle_detection_test";
        createSchema(schema);
        createProperty(schema, stringProperty("A", "a"));
        createProperty(schema, stringProperty("B", "b"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "a to b", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "a", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "b", "fromA"))));
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "b to a", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "b", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "a", "fromB"))));

        long id = createInstance(schema, Map.of("a", "start", "b", "start"));
        updateInstance(schema, id, Map.of("a", "changed"), 0L);

        String instance = getInstance(schema, id);
        assertThat(instance).contains("\"b\":\"fromA\"");
        assertThat(instance).contains("\"a\":\"fromB\"");

        List<String> warnings = logAppender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(warnings).anyMatch(m -> m.contains("cycle detection"));
        assertThat(warnings).noneMatch(m -> m.contains("max-chain-depth"));
    }

    @Test
    void aThreeWorkflowRingCycleIsStoppedAfterOneFullLap() throws Exception {
        // A chain-containment check could wrongly pass a 2-workflow toggle if it only compared against
        // the chain's last entry instead of the whole chain (each toggle's "other side" is never the
        // immediately preceding hop). A 3-node ring -- p1 -> p2 -> p3 -> p1 -- would still slip past a
        // last-entry-only check (the repeat, p1 -> p2 again, isn't adjacent to the first p1 -> p2 hop
        // either) the same way, so this doesn't by itself rule out that narrower bug, but it does prove
        // the guard generalizes past the simplest two-workflow case to a longer lineage.
        String schema = "wf_ring_cycle_test";
        createSchema(schema);
        createProperty(schema, stringProperty("P1", "p1"));
        createProperty(schema, stringProperty("P2", "p2"));
        createProperty(schema, stringProperty("P3", "p3"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "p1 to p2", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "p1", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "p2", "viaP1"))));
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "p2 to p3", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "p2", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "p3", "viaP2"))));
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "p3 to p1", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "p3", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "p1", "viaP3"))));

        long id = createInstance(schema, Map.of("p1", "start", "p2", "start", "p3", "start"));
        updateInstance(schema, id, Map.of("p1", "go"), 0L);

        String instance = getInstance(schema, id);
        assertThat(instance).contains("\"p2\":\"viaP1\"");
        assertThat(instance).contains("\"p3\":\"viaP2\"");
        assertThat(instance).contains("\"p1\":\"viaP3\"");

        List<String> warnings = logAppender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(warnings).anyMatch(m -> m.contains("cycle detection"));
        assertThat(warnings).noneMatch(m -> m.contains("max-chain-depth"));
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

    private void createWorkflow(WorkflowDefinitionCreateRequest request) throws Exception {
        String response = mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        workflowIdsToDelete.push(objectMapper.readTree(response).get("id").asLong());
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
}
