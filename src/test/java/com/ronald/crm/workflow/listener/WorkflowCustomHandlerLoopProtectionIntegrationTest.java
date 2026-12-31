package com.ronald.crm.workflow.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ronald.crm.instance.service.InstanceService;
import com.ronald.crm.instance.web.dto.InstanceCreateRequest;
import com.ronald.crm.instance.web.dto.InstanceUpdateRequest;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.workflow.domain.WorkflowActionType;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.handler.WorkflowActionContext;
import com.ronald.crm.workflow.handler.WorkflowActionHandler;
import com.ronald.crm.workflow.web.dto.WorkflowActionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/**
 * A {@code CUSTOM} handler writing instances through the ordinary {@code InstanceService} methods must
 * be covered by the same chain-depth/cycle guards as an {@code UPDATE_PROPERTY} action, without the
 * handler author having to pass anything along.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WorkflowCustomHandlerLoopProtectionIntegrationTest {

    private static final String SCHEMA = "wf_custom_loop_test";
    private static final String INSTANCES = "/api/data/" + SCHEMA + "/instances";

    @TestConfiguration
    static class HandlerConfig {

        @Bean
        InstanceWritingHandler instanceWritingHandler(InstanceService instanceService) {
            return new InstanceWritingHandler(instanceService);
        }
    }

    /** Writes an instance on every run; {@code MAX_RUNS} only bounds the damage if the guards regress. */
    static class InstanceWritingHandler implements WorkflowActionHandler {

        private static final int MAX_RUNS = 3;

        private final InstanceService instanceService;
        private final List<Long> triggeringInstanceIds = new ArrayList<>();

        InstanceWritingHandler(InstanceService instanceService) {
            this.instanceService = instanceService;
        }

        @Override
        public void execute(WorkflowActionContext context) {
            triggeringInstanceIds.add(context.instanceId());
            if (triggeringInstanceIds.size() >= MAX_RUNS) {
                return;
            }
            String schema = context.schemaInternalName();
            Map<String, Object> properties = Map.of("status", "run" + triggeringInstanceIds.size());
            switch (context.actionParams().get("write")) {
                case "create" -> instanceService.create(schema, new InstanceCreateRequest(properties));
                case "update" -> instanceService.update(schema, context.instanceId(), new InstanceUpdateRequest(
                        properties, instanceService.get(schema, context.instanceId()).version()));
                case "delete" -> instanceService.delete(schema, Long.valueOf(context.actionParams().get("targetId")), false);
                default -> throw new IllegalArgumentException("unknown write: " + context.actionParams());
            }
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InstanceWritingHandler handler;

    private final Deque<Long> workflowIdsToDelete = new ArrayDeque<>();

    @BeforeEach
    void createSchema() throws Exception {
        handler.triggeringInstanceIds.clear();
        postJson("/api/metadata/schemas", new SchemaDefinitionCreateRequest(SCHEMA, SCHEMA, null, null));
        for (String property : List.of("status", "flag")) {
            postJson("/api/metadata/schemas/" + SCHEMA + "/properties", new SchemaPropertyCreateRequest(
                    property, property, null, null, PropertyType.STRING, null, null, null, null, null, null, null));
        }
    }

    @AfterEach
    void cleanUp() throws Exception {
        while (!workflowIdsToDelete.isEmpty()) {
            mockMvc.perform(delete("/api/workflows/" + workflowIdsToDelete.pop()));
        }
        mockMvc.perform(delete("/api/metadata/schemas/" + SCHEMA + "?cascade=true"));
    }

    @Test
    void aHandlerUpdatingItsOwnInstanceDoesNotRetriggerItsWorkflowButTheNextApiWriteDoes() throws Exception {
        createWorkflow(WorkflowTriggerType.INSTANCE_UPDATED, customAction(Map.of("write", "update")));
        long id = createInstance();

        updateStatus(id, "first", 0);
        assertThat(handler.triggeringInstanceIds).containsExactly(id);

        // The chain ends with the workflow run: a new direct write starts from an empty one again.
        updateStatus(id, "second", 2);
        assertThat(handler.triggeringInstanceIds).containsExactly(id, id);
    }

    @Test
    void aHandlerCreatingAnInstanceOfTheSameSchemaDoesNotRecurseButOtherWorkflowsStillRunForIt() throws Exception {
        createWorkflow(WorkflowTriggerType.INSTANCE_CREATED, customAction(Map.of("write", "create")));
        createWorkflow(WorkflowTriggerType.INSTANCE_CREATED,
                new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "flagged"));

        long id = createInstance();

        assertThat(handler.triggeringInstanceIds).containsExactly(id);
        mockMvc.perform(get(INSTANCES))
                .andExpect(jsonPath("$.content.length()", is(2)))
                .andExpect(jsonPath("$.content[0].properties.flag", is("flagged")))
                .andExpect(jsonPath("$.content[1].properties.flag", is("flagged")));
    }

    @Test
    void aHandlerDeletingAnotherInstanceDoesNotRetriggerItsWorkflow() throws Exception {
        long deletedByApi = createInstance();
        long deletedByHandler = createInstance();
        createWorkflow(WorkflowTriggerType.INSTANCE_DELETED,
                customAction(Map.of("write", "delete", "targetId", String.valueOf(deletedByHandler))));

        mockMvc.perform(delete(INSTANCES + "/" + deletedByApi)).andExpect(status().isNoContent());

        assertThat(handler.triggeringInstanceIds).containsExactly(deletedByApi);
        mockMvc.perform(get(INSTANCES + "/" + deletedByHandler)).andExpect(status().isNotFound());
    }

    private static WorkflowActionRequest customAction(Map<String, String> params) {
        return new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "instanceWritingHandler", params);
    }

    private void createWorkflow(WorkflowTriggerType trigger, WorkflowActionRequest action) throws Exception {
        workflowIdsToDelete.push(idOf(postJson("/api/workflows", new WorkflowDefinitionCreateRequest(
                SCHEMA, "loop test " + trigger, trigger, null, null, List.of(), List.of(action)))));
    }

    private long createInstance() throws Exception {
        return idOf(postJson(INSTANCES, new InstanceCreateRequest(Map.of("status", "new"))));
    }

    private void updateStatus(long id, String value, long version) throws Exception {
        mockMvc.perform(put(INSTANCES + "/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new InstanceUpdateRequest(Map.of("status", value), version))))
                .andExpect(status().isOk());
    }

    private ResultActions postJson(String path, Object content) throws Exception {
        return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(content))).andExpect(status().isCreated());
    }

    private static long idOf(ResultActions actions) throws Exception {
        return Long.parseLong(JsonPath.read(actions.andReturn().getResponse().getContentAsString(), "$.id").toString());
    }
}
