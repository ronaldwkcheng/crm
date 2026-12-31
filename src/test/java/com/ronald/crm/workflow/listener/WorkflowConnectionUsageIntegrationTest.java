package com.ronald.crm.workflow.listener;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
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
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/**
 * The number of database connections one write holds must not grow with the length of the workflow
 * chain it sets off. A full-depth chain therefore has to complete on a pool far smaller than the
 * chain is long: two connections for the write and its workflows, one spare for the async listeners.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "crm.workflow.max-chain-depth=5",
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.connection-timeout=2000"
})
class WorkflowConnectionUsageIntegrationTest {

    private static final String SCHEMA = "wf_connection_usage_test";
    private static final String INSTANCES = "/api/data/" + SCHEMA + "/instances";
    private static final int CHAIN_LENGTH = 5;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private final Deque<Long> workflowIdsToDelete = new ArrayDeque<>();

    @AfterEach
    void cleanUp() throws Exception {
        while (!workflowIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/workflows/" + workflowIdsToDelete.pop()));
        }
        mockMvc.perform(delete("/api/metadata/schemas/" + SCHEMA + "?cascade=true"));
    }

    @Test
    void aFullDepthChainCompletesOnAPoolSmallerThanTheChain() throws Exception {
        postJson("/api/metadata/schemas", new SchemaDefinitionCreateRequest(SCHEMA, SCHEMA, null, null));
        for (int i = 0; i <= CHAIN_LENGTH; i++) {
            postJson("/api/metadata/schemas/" + SCHEMA + "/properties", new SchemaPropertyCreateRequest(
                    "p" + i, "p" + i, null, null, PropertyType.STRING, null, null, null, null, null, null, null));
        }
        for (int i = 0; i < CHAIN_LENGTH; i++) {
            workflowIdsToDelete.push(idOf(postJson("/api/workflows", new WorkflowDefinitionCreateRequest(
                    SCHEMA, "hop " + i, WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "p" + i, null, List.of(),
                    List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "p" + (i + 1), "reached"))))));
        }
        long id = idOf(postJson(INSTANCES, new InstanceCreateRequest(Map.of("p0", "start"))));

        ResultActions updated = mockMvc.perform(put(INSTANCES + "/" + id).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new InstanceUpdateRequest(Map.of("p0", "go"), 0L))));

        updated.andExpect(status().isOk());
        for (int i = 1; i <= CHAIN_LENGTH; i++) {
            updated.andExpect(jsonPath("$.properties.p" + i, is("reached")));
        }
    }

    private ResultActions postJson(String path, Object content) throws Exception {
        return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(content))).andExpect(status().isCreated());
    }

    private static long idOf(ResultActions actions) throws Exception {
        return Long.parseLong(JsonPath.read(actions.andReturn().getResponse().getContentAsString(), "$.id").toString());
    }
}
