package com.ronald.crm.workflow.listener;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ronald.crm.instance.web.dto.InstanceBatchUpdateItem;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/**
 * An instance write's own response must already reflect whatever workflows that write triggered:
 * they run synchronously after commit and may bump the instance's version, so a response built inside
 * the write's transaction would hand the client a version its next update gets a 409 for.
 *
 * <p>Not {@code @Transactional}, for the same reason as {@code WorkflowEventListenerIntegrationTest}:
 * workflows only fire after a real commit.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WorkflowInstanceResponseFreshnessIntegrationTest {

    private static final String SCHEMA = "wf_response_freshness_test";
    private static final String INSTANCES = "/api/data/" + SCHEMA + "/instances";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private final Deque<Long> workflowIdsToDelete = new ArrayDeque<>();

    @BeforeEach
    void createSchemaWithWorkflows() throws Exception {
        postJson("/api/metadata/schemas", new SchemaDefinitionCreateRequest(SCHEMA, SCHEMA, null, null))
                .andExpect(status().isCreated());
        for (String property : List.of("status", "flag")) {
            postJson("/api/metadata/schemas/" + SCHEMA + "/properties", new SchemaPropertyCreateRequest(
                    property, property, null, null, PropertyType.STRING, null, null, null, null, null, null, null))
                    .andExpect(status().isCreated());
        }
        createWorkflow("flag on create", WorkflowTriggerType.INSTANCE_CREATED, null, "created");
        createWorkflow("flag on status change", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "status", "changed");
    }

    @AfterEach
    void cleanUp() throws Exception {
        while (!workflowIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/workflows/" + workflowIdsToDelete.pop()));
        }
        mockMvc.perform(delete("/api/metadata/schemas/" + SCHEMA + "?cascade=true"));
    }

    @Test
    void restResponsesReflectWorkflowWritesAndTheirVersionIsUsableForTheNextUpdate() throws Exception {
        String created = body(postJson(INSTANCES, new InstanceCreateRequest(Map.of("status", "new")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version", is(1)))
                .andExpect(jsonPath("$.properties.flag", is("created"))));

        String updated = body(putStatus(readLong(created, "$.id"), "open", readLong(created, "$.version"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version", is(3)))
                .andExpect(jsonPath("$.properties.status", is("open")))
                .andExpect(jsonPath("$.properties.flag", is("changed"))));

        putStatus(readLong(created, "$.id"), "closed", readLong(updated, "$.version"))
                .andExpect(status().isOk());
    }

    @Test
    void batchResponsesReflectWorkflowWrites() throws Exception {
        String created = body(postJson(INSTANCES + "/batch/create", List.of(
                new InstanceCreateRequest(Map.of("status", "a")), new InstanceCreateRequest(Map.of("status", "b"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].data.version", is(1)))
                .andExpect(jsonPath("$.results[1].data.version", is(1)))
                .andExpect(jsonPath("$.results[1].data.properties.flag", is("created"))));

        postJson(INSTANCES + "/batch/update", List.of(new InstanceBatchUpdateItem(
                readLong(created, "$.results[0].data.id"), new InstanceUpdateRequest(Map.of("status", "c"), 1L))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].success", is(true)))
                .andExpect(jsonPath("$.results[0].data.version", is(3)))
                .andExpect(jsonPath("$.results[0].data.properties.flag", is("changed")));
    }

    @Test
    void graphQlResponsesReflectWorkflowWrites() throws Exception {
        String created = body(graphQl("mutation($p: JSON!) { createInstance(schemaInternalName: \"" + SCHEMA
                + "\", properties: $p) { id version properties } }", Map.of("p", Map.of("status", "new")))
                .andExpect(jsonPath("$.data.createInstance.version", is(1)))
                .andExpect(jsonPath("$.data.createInstance.properties.flag", is("created"))));

        graphQl("mutation($id: ID!, $p: JSON!, $v: Long!) { updateInstance(schemaInternalName: \"" + SCHEMA
                + "\", id: $id, properties: $p, version: $v) { version properties } }",
                Map.of("id", readLong(created, "$.data.createInstance.id"), "p", Map.of("status", "open"), "v", 1))
                .andExpect(jsonPath("$.data.updateInstance.version", is(3)))
                .andExpect(jsonPath("$.data.updateInstance.properties.flag", is("changed")));
    }

    private void createWorkflow(String name, WorkflowTriggerType trigger, String triggerProperty, String flagValue) throws Exception {
        String response = body(postJson("/api/workflows", new WorkflowDefinitionCreateRequest(
                SCHEMA, name, trigger, triggerProperty, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", flagValue))))
                .andExpect(status().isCreated()));
        workflowIdsToDelete.push(readLong(response, "$.id"));
    }

    private ResultActions putStatus(long id, String value, long version) throws Exception {
        return mockMvc.perform(put(INSTANCES + "/" + id).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new InstanceUpdateRequest(Map.of("status", value), version))));
    }

    private ResultActions graphQl(String query, Map<String, Object> variables) throws Exception {
        return postJson("/graphql", Map.of("query", query, "variables", variables)).andExpect(status().isOk());
    }

    private ResultActions postJson(String path, Object content) throws Exception {
        return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(content)));
    }

    private static String body(ResultActions actions) throws Exception {
        return actions.andReturn().getResponse().getContentAsString();
    }

    private static long readLong(String json, String path) {
        return Long.parseLong(JsonPath.read(json, path).toString());
    }
}
