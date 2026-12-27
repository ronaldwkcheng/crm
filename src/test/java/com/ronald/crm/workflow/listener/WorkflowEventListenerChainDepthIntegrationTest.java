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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Covers workflow-triggers-workflow propagation beyond a single hop: a straight-line chain of three
 * {@code PROPERTY_VALUE_CHANGED} workflows (a changing sets b, b changing sets c, c changing sets d),
 * with {@code crm.workflow.max-chain-depth} pinned to 2 so the cap lands mid-chain -- the third hop
 * must never run. A non-cyclic chain is used deliberately: cycle detection (A -> B -> A) is a
 * separate, not-yet-built guard, so this test only needs to prove the chain-id actually threads
 * through more than one hop and that the configured cap still stops it, not reason about cycles.
 *
 * <p>Separate {@code @SpringBootTest} context from {@code WorkflowEventListenerIntegrationTest}
 * because it needs a different {@code crm.workflow.max-chain-depth} value.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "crm.workflow.max-chain-depth=2")
class WorkflowEventListenerChainDepthIntegrationTest {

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
    void aChainRunsUpToTheConfiguredDepthThenStops() throws Exception {
        String schema = "wf_chain_depth_test";
        createSchema(schema);
        createProperty(schema, stringProperty("A", "a"));
        createProperty(schema, stringProperty("B", "b"));
        createProperty(schema, stringProperty("C", "c"));
        createProperty(schema, stringProperty("D", "d"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "a to b", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "a", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "b", "fromA"))));
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "b to c", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "b", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "c", "fromB"))));
        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "c to d", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "c", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "d", "fromC"))));

        long id = createInstance(schema, Map.of("a", "start", "b", "start", "c", "start", "d", "start"));
        updateInstance(schema, id, Map.of("a", "changed"), 0L);

        String instance = getInstance(schema, id);
        // "a to b" (chain [] -> [aToB], size 1 <= cap 2) and "b to c" (chain -> [aToB, bToC], size 2
        // <= cap 2) both ran. Their event carries a chain already at the cap, so "c to d" never ran:
        // d is untouched by this chain (stays "start").
        assertThat(instance).contains("\"b\":\"fromA\"");
        assertThat(instance).contains("\"c\":\"fromB\"");
        assertThat(instance).contains("\"d\":\"start\"");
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
