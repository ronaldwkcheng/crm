package com.ronald.crm.metadata.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.workflow.domain.WorkflowActionType;
import com.ronald.crm.workflow.domain.WorkflowConditionOperator;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.web.dto.WorkflowActionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowConditionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Covers {@code SchemaPropertyValidator.validateDelete}'s workflow-reference guard, the third of its three checks. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SchemaPropertyWorkflowDeleteGuardTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void deletingAPropertyUsedAsAWorkflowsTriggerPropertyIsBlocked() throws Exception {
        String schema = "wf_delete_guard_trigger_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status", "status"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "fires on status change", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "status", null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "notifySlack", null))));

        mockMvc.perform(delete("/api/metadata/schemas/" + schema + "/properties/status"))
                .andExpect(status().isConflict());
    }

    @Test
    void deletingAPropertyUsedInAWorkflowConditionIsBlocked() throws Exception {
        String schema = "wf_delete_guard_condition_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Status", "status"));
        createProperty(schema, stringProperty("Flag", "flag"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "runs when status is open", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(new WorkflowConditionRequest("status", WorkflowConditionOperator.EQUALS, "open")),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "ran"))));

        mockMvc.perform(delete("/api/metadata/schemas/" + schema + "/properties/status"))
                .andExpect(status().isConflict());
    }

    @Test
    void deletingAPropertyTargetedByAWorkflowUpdatePropertyActionIsBlocked() throws Exception {
        String schema = "wf_delete_guard_action_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Flag", "flag"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "sets flag on create", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "flag", "ran"))));

        mockMvc.perform(delete("/api/metadata/schemas/" + schema + "/properties/flag"))
                .andExpect(status().isConflict());
    }

    @Test
    void deletingAPropertyNoWorkflowReferencesIsAllowed() throws Exception {
        String schema = "wf_delete_guard_unreferenced_test";
        createSchema(schema);
        createProperty(schema, stringProperty("Notes", "notes"));

        createWorkflow(new WorkflowDefinitionCreateRequest(
                schema, "unrelated workflow", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(), List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "notifySlack", null))));

        mockMvc.perform(delete("/api/metadata/schemas/" + schema + "/properties/notes"))
                .andExpect(status().isNoContent());
    }

    private void createSchema(String internalName) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new SchemaDefinitionCreateRequest(internalName, internalName, null, null))));
    }

    private void createProperty(String schemaInternalName, SchemaPropertyCreateRequest request) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas/" + schemaInternalName + "/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());
    }

    private void createWorkflow(WorkflowDefinitionCreateRequest request) throws Exception {
        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());
    }

    private SchemaPropertyCreateRequest stringProperty(String displayName, String internalName) {
        return new SchemaPropertyCreateRequest(
                displayName, internalName, null, null, PropertyType.STRING, null, null, null, null, null, null, null);
    }
}
