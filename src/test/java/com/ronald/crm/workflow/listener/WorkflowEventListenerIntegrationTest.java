package com.ronald.crm.workflow.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyUpdateRequest;
import com.ronald.crm.workflow.domain.WorkflowActionType;
import com.ronald.crm.workflow.domain.WorkflowConditionOperator;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.web.dto.WorkflowActionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowConditionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises {@code WorkflowEventListener}/{@code WorkflowActionExecutor} end to end through the real
 * create/update endpoints, mirroring {@code CalculatedPropertyComputeIntegrationTest}'s approach:
 * {@code @TransactionalEventListener(phase = AFTER_COMMIT)} never fires inside a test transaction that
 * never commits, so this deliberately does NOT use the class-level {@code @Transactional} rollback
 * other web tests use. Every schema/workflow this test creates is cleaned up explicitly. Unlike that
 * test, no polling/latch is needed here: {@code WorkflowEventListener} is synchronous (not
 * {@code @Async}), so a workflow's effects are already visible by the time the triggering
 * create/update call returns.
 *
 * <p>Pins {@code crm.workflow.max-chain-depth} to 1 so every test here (all single-hop scenarios,
 * except the dedicated single-level-guard test below) runs under the same cap Phase 1 hardcoded.
 * {@code WorkflowEventListenerChainDepthIntegrationTest} covers propagation beyond one hop.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "crm.workflow.max-chain-depth=1")
class WorkflowEventListenerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private final Deque<Long> workflowIdsToDelete = new ArrayDeque<>();
    private final Deque<String> schemasToDelete = new ArrayDeque<>();

    @AfterEach
    void cleanUp() throws Exception {
        while (!workflowIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/workflows/" + workflowIdsToDelete.pop()));
        }
        while (!schemasToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/metadata/schemas/" + schemasToDelete.pop() + "?cascade=true"));
        }
    }

    @Test
    void instanceCreatedTriggerRunsItsUpdatePropertyAction() throws Exception {
        String schema = "wf_listener_created_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Flag", "flag"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "set flag on create", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "auto-set"))));

        long id = createInstance(schema, Map.of());
        assertThat(getInstance(schema, id)).contains("\"flag\":\"auto-set\"");
    }

    @Test
    void anUnmetConditionBlocksTheActionAndAMetOneRunsIt() throws Exception {
        String schema = "wf_listener_condition_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status", "status"));
        createProperty(schema, stringProperty("Flag", "flag"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "set flag when approved", WorkflowTriggerType.INSTANCE_UPDATED, null, null,
                List.of(new WorkflowConditionRequest("status", WorkflowConditionOperator.EQUALS, "approved")),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "processed"))));

        long id = createInstance(schema, Map.of("status", "pending"));
        updateInstance(schema, id, Map.of("status", "pending"), 0L);
        assertThat(getInstance(schema, id)).doesNotContain("\"flag\"");

        updateInstance(schema, id, Map.of("status", "approved"), 1L);
        assertThat(getInstance(schema, id)).contains("\"flag\":\"processed\"");
    }

    @Test
    void propertyValueChangedTriggerIgnoresChangesToOtherProperties() throws Exception {
        String schema = "wf_listener_scoped_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status A", "statusA"));
        createProperty(schema, stringProperty("Status B", "statusB"));
        createProperty(schema, stringProperty("Flag", "flag"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "react to statusA only", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "statusA", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "a-changed"))));

        long id = createInstance(schema, Map.of("statusA", "x", "statusB", "y"));
        updateInstance(schema, id, Map.of("statusB", "z"), 0L);
        assertThat(getInstance(schema, id)).doesNotContain("\"flag\"");

        updateInstance(schema, id, Map.of("statusA", "x2"), 1L);
        assertThat(getInstance(schema, id)).contains("\"flag\":\"a-changed\"");
    }

    @Test
    void anInactiveWorkflowNeverRuns() throws Exception {
        String schema = "wf_listener_inactive_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Flag", "flag"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "inactive", WorkflowTriggerType.INSTANCE_CREATED, null, false,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "should-not-run"))));

        long id = createInstance(schema, Map.of());
        assertThat(getInstance(schema, id)).doesNotContain("\"flag\"");
    }

    @Test
    void oneWorkflowThrowingDoesNotStopASiblingWorkflowMatchedByTheSameEvent() throws Exception {
        String schema = "wf_listener_failure_isolation_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Notes", "notes"));
        createProperty(schema, stringProperty("Flag", "flag"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "targets a property that becomes unwritable", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "notes", "x"))));
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "still runs despite the sibling above failing", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "ran"))));

        // WorkflowValidator only checks the target property is writable at workflow-save time; making
        // it READ_ONLY afterward makes the first workflow's action fail at execution time with the
        // same ValidationException a direct API write to a READ_ONLY property would get.
        // WorkflowActionExecutor#execute runs each workflow in its own REQUIRES_NEW transaction
        // precisely so this failure can't poison the sibling workflow's own write underneath it.
        mockMvc.perform(put("/api/metadata/schemas/" + schema + "/properties/notes").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new SchemaPropertyUpdateRequest("Notes", null, null, PropertyVisibility.READ_ONLY, false, 0L))))
                .andExpect(status().isOk());

        long id = createInstance(schema, Map.of());
        assertThat(getInstance(schema, id)).contains("\"flag\":\"ran\"");
    }

    @Test
    void aWorkflowCausedChangeNeverTriggersAnotherWorkflowOneLevelDown() throws Exception {
        String schema = "wf_listener_single_level_test";
        createSchema(schema);
        createProperty(schema, stringProperty("A", "a"));
        createProperty(schema, stringProperty("B", "b"));

        // Two workflows set up to cascade into each other if the single-level guard didn't stop them:
        // a changing sets b, and b changing sets a back.
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "a to b", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "a", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "b", "fromA"))));
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "b to a", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "b", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "a", "fromB"))));

        long id = createInstance(schema, Map.of("a", "start", "b", "start"));
        updateInstance(schema, id, Map.of("a", "changed"), 0L);

        String instance = getInstance(schema, id);
        // "a to b" ran (chain [] -> [aToB]): b became "fromA". Its resulting PROPERTY_VALUE_CHANGED
        // event carries a chain already at the configured cap of 1, which the depth guard drops, so
        // "b to a" never ran: a stays exactly as the external update left it, never overwritten to "fromB".
        assertThat(instance).contains("\"a\":\"changed\"");
        assertThat(instance).contains("\"b\":\"fromA\"");
    }

    @Test
    void multipleActionsOnOneWorkflowRunInSequenceIndexOrderRegardlessOfRequestOrder() throws Exception {
        String schema = "wf_listener_sequence_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Value", "value"));

        // Both actions write the same property; submitted with the higher sequenceIndex first in the
        // request array, so this only passes if execution actually follows sequenceIndex, not array order.
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "last write wins by sequenceIndex", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(1, WorkflowActionType.UPDATE_PROPERTY, "value", "second"),
                        new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "value", "first"))));

        long id = createInstance(schema, Map.of());
        assertThat(getInstance(schema, id)).contains("\"value\":\"second\"");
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
