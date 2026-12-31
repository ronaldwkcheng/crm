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
import com.ronald.crm.workflow.domain.WorkflowConditionOperator;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.handler.NotifySlackWorkflowActionHandler;
import com.ronald.crm.workflow.web.dto.WorkflowActionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowConditionRequest;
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
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises the {@code CUSTOM} workflow action end to end: {@code WorkflowEventListener} ->
 * {@code WorkflowActionExecutor} -> the registered {@code notifySlack} handler bean. Same
 * non-{@code @Transactional}, manual-cleanup approach as the other listener integration tests (
 * {@code AFTER_COMMIT} never fires inside a test transaction that never commits).
 */
@SpringBootTest
@AutoConfigureMockMvc
class WorkflowCustomActionIntegrationTest {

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
        ((Logger) LoggerFactory.getLogger(NotifySlackWorkflowActionHandler.class)).addAppender(logAppender);
    }

    @AfterEach
    void detachLogCaptureAndCleanUp() throws Exception {
        ((Logger) LoggerFactory.getLogger(NotifySlackWorkflowActionHandler.class)).detachAppender(logAppender);
        while (!workflowIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/workflows/" + workflowIdsToDelete.pop()));
        }
        while (!schemasToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/metadata/schemas/" + schemasToDelete.pop() + "?cascade=true"));
        }
    }

    @Test
    void notifySlackHandlerRunsWithTheTriggeringInstancesContextAndTheActionsParams() throws Exception {
        String schema = "wf_custom_action_context_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status", "status"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "notify on create", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null,
                        "notifySlack", Map.of("channel", "#deals", "message", "a deal moved")))));

        createInstance(schema, Map.of("status", "open"));

        List<String> infoLogs = logAppender.list.stream()
                .filter(e -> e.getLevel() == Level.INFO)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(infoLogs).anySatisfy(message -> {
            assertThat(message).contains("schema=" + schema);
            assertThat(message).contains("channel=#deals");
            assertThat(message).contains("message=\"a deal moved\"");
            assertThat(message).contains("status=open");
        });
    }

    @Test
    void aCustomActionSeesAnEarlierUpdatePropertyActionsEffectWithinTheSameWorkflow() throws Exception {
        String schema = "wf_custom_action_sequencing_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status", "status"));

        // sequenceIndex 0 changes "status" before sequenceIndex 1's CUSTOM action runs; each action
        // re-fetches the instance immediately before it runs (see WorkflowActionExecutor), so the
        // handler must see "updated", not the "open" the instance was created with.
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "update then notify", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "status", "updated"),
                        new WorkflowActionRequest(1, WorkflowActionType.CUSTOM, null, null,
                                "notifySlack", Map.of("channel", "#deals")))));

        createInstance(schema, Map.of("status", "open"));

        List<String> infoLogs = logAppender.list.stream()
                .filter(e -> e.getLevel() == Level.INFO)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(infoLogs).anySatisfy(message -> {
            assertThat(message).contains("status=updated");
            assertThat(message).doesNotContain("status=open");
        });
    }

    @Test
    void aCustomHandlerThrowingAbortsOnlyItsOwnWorkflowsRemainingActionsNotASiblingWorkflow() throws Exception {
        String schema = "wf_custom_action_failure_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Notes", "notes"));
        createProperty(schema, stringProperty("Flag", "flag"));

        // First action fails (forceFailure test seam); its second action, UPDATE_PROPERTY on "notes",
        // must never run as a result.
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "fails partway through", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "notifySlack", Map.of("forceFailure", "true")),
                        new WorkflowActionRequest(1, WorkflowActionType.UPDATE_PROPERTY, "notes", "shouldNotRun"))));
        // Sibling workflow matched by the same event; must still run to completion.
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "still runs despite the sibling above failing", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "ran"))));

        long id = createInstance(schema, Map.of());

        String instance = getInstance(schema, id);
        assertThat(instance).doesNotContain("\"notes\":\"shouldNotRun\"");
        assertThat(instance).contains("\"flag\":\"ran\"");
    }

    @Test
    void customActionOnInstanceDeletedSeesTheDeletedInstancesLastKnownPropertyValues() throws Exception {
        String schema = "wf_custom_action_instance_deleted_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status", "status"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "notify on delete", WorkflowTriggerType.INSTANCE_DELETED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null,
                        "notifySlack", Map.of("channel", "#deals", "message", "a deal was removed")))));

        long id = createInstance(schema, Map.of("status", "open"));
        mockMvc.perform(delete("/api/data/" + schema + "/instances/" + id)).andExpect(status().isNoContent());

        // The instance (and its property values) is already gone by the time this AFTER_COMMIT listener
        // runs; the handler must still see "status=open" from InstanceDeletedEvent's pre-deletion
        // snapshot, not an empty/missing properties map.
        List<String> infoLogs = logAppender.list.stream()
                .filter(e -> e.getLevel() == Level.INFO)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(infoLogs).anySatisfy(message -> {
            assertThat(message).contains("schema=" + schema);
            assertThat(message).contains("channel=#deals");
            assertThat(message).contains("status=open");
        });
    }

    @Test
    void workflowConditionOnInstanceDeletedIsEvaluatedAgainstTheLastKnownPropertyValues() throws Exception {
        String schema = "wf_custom_action_instance_deleted_condition_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status", "status"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "notify only if status was closed", WorkflowTriggerType.INSTANCE_DELETED, null, null,
                List.of(new WorkflowConditionRequest("status", WorkflowConditionOperator.EQUALS, "closed")),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "notifySlack", Map.of()))));

        long openId = createInstance(schema, Map.of("status", "open"));
        mockMvc.perform(delete("/api/data/" + schema + "/instances/" + openId)).andExpect(status().isNoContent());
        long closedId = createInstance(schema, Map.of("status", "closed"));
        mockMvc.perform(delete("/api/data/" + schema + "/instances/" + closedId)).andExpect(status().isNoContent());

        List<String> infoLogs = logAppender.list.stream()
                .filter(e -> e.getLevel() == Level.INFO)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(infoLogs).hasSize(1);
        assertThat(infoLogs.get(0)).contains("instanceId=" + closedId);
    }

    @Test
    void aWorkflowsChainedEffectsFinishBeforeItsSiblingRuns() throws Exception {
        String schema = "wf_custom_action_order_test";
        createSchema(schema);
        createProperty(schema, stringProperty("A", "a"));
        createProperty(schema, stringProperty("B", "b"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "a to b", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "a", null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "b", "fromA"))));
        createWorkflow(notifying(schema, WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "a", "sibling"));
        createWorkflow(notifying(schema, WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "b", "chained"));
        createWorkflow(notifying(schema, WorkflowTriggerType.INSTANCE_UPDATED, null, "updated"));

        long id = createInstance(schema, Map.of("a", "start"));
        mockMvc.perform(put("/api/data/" + schema + "/instances/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceUpdateRequest(Map.of("a", "changed"), 0L))))
                .andExpect(status().isOk());

        // "a to b" causes its own property-change and update events; both are fully handled before the
        // sibling matched by the original change, and the original write's own update event comes last.
        assertThat(logAppender.list).extracting(e -> e.getFormattedMessage().replaceAll(".*message=\"(\\w+)\".*", "$1"))
                .containsExactly("chained", "updated", "sibling", "updated");
    }

    private static WorkflowDefinitionCreateRequest notifying(String schema, WorkflowTriggerType trigger, String property, String message) {
        return new WorkflowDefinitionCreateRequest(schema, message, trigger, property, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "notifySlack", Map.of("message", message))));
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

    private String getInstance(String schemaInternalName, long id) throws Exception {
        return mockMvc.perform(get("/api/data/" + schemaInternalName + "/instances/" + id))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
}
