package com.ronald.crm.workflow.web;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.web.dto.EnumTypeCreateRequest;
import com.ronald.crm.metadata.web.dto.EnumValueCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyFormulaDependencyRequest;
import com.ronald.crm.workflow.domain.WorkflowActionType;
import com.ronald.crm.workflow.domain.WorkflowConditionOperator;
import com.ronald.crm.workflow.domain.WorkflowTriggerType;
import com.ronald.crm.workflow.web.dto.WorkflowActionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowConditionRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionUpdateRequest;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises {@code WorkflowValidator}/{@code WorkflowAssembler}/{@code WorkflowDefinitionController}
 * through the real schema/enum-type/property endpoints, mirroring
 * {@code CalculatedPropertyComputeIntegrationTest}'s build-a-throwaway-schema approach -- the seeded
 * "customer" schema has no SELECT_MULTIPLE or CALCULATED property to exercise
 * CONTAINS/NOT_CONTAINS and the CALCULATED rejection paths against. Unlike that test, this one has no
 * AFTER_COMMIT listener to exercise yet (that's Phase 1 PR 3), so it uses the same class-level
 * {@code @Transactional} rollback as {@code WebhookControllerTest} and needs no manual cleanup.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class WorkflowDefinitionControllerTest {

    private static final String SCHEMA = "workflow_test_subject";
    private static final String STATUS_ENUM = "workflow_test_status";
    private static final String TAG_ENUM = "workflow_test_tag";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EntityManager entityManager;

    @BeforeEach
    void setUpSchema() throws Exception {
        mockMvc.perform(post("/api/metadata/enum-types").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new EnumTypeCreateRequest(STATUS_ENUM, STATUS_ENUM, null, null))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/metadata/enum-types/" + STATUS_ENUM + "/values").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new EnumValueCreateRequest("Active", "ACTIVE", 1))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/metadata/enum-types/" + STATUS_ENUM + "/values").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new EnumValueCreateRequest("Inactive", "INACTIVE", 2))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/metadata/enum-types").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new EnumTypeCreateRequest(TAG_ENUM, TAG_ENUM, null, null))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/metadata/enum-types/" + TAG_ENUM + "/values").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new EnumValueCreateRequest("VIP", "VIP", 1))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/metadata/enum-types/" + TAG_ENUM + "/values").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new EnumValueCreateRequest("New", "NEW", 2))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/metadata/schemas").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new SchemaDefinitionCreateRequest(SCHEMA, SCHEMA, null, null))))
                .andExpect(status().isCreated());
        createProperty(stringProperty("Notes", "notes"));
        createProperty(numberProperty("Score", "score"));
        createProperty(new SchemaPropertyCreateRequest(
                "Status", "status", null, null, PropertyType.SELECT_SINGLE, null, STATUS_ENUM, null, null, null, null, null));
        createProperty(new SchemaPropertyCreateRequest(
                "Tags", "tags", null, null, PropertyType.SELECT_MULTIPLE, null, TAG_ENUM, null, null, null, null, null));
        createProperty(new SchemaPropertyCreateRequest(
                "Read Only Note", "readOnlyNote", null, null, PropertyType.STRING, PropertyVisibility.READ_ONLY, null, null, null, null, null, null));
        createProperty(new SchemaPropertyCreateRequest(
                "Double Score", "doubleScore", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "prop('score') * 2",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "score", null, null))));

        // This whole test method runs in one transaction/persistence context (@Transactional on the
        // class). Without this, the EnumTypeDefinition instance loaded above while assembling its
        // *own* creation response (where it legitimately has zero values yet) stays in the
        // first-level cache with that now-stale, already-initialized empty `values` collection for
        // the rest of the test, even after the EnumValueDefinition rows are inserted via a separate
        // repository call that never touches that in-memory collection. Clearing here forces every
        // later lookup (e.g. WorkflowValidator's enum-membership check) to reload fresh from the DB.
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void createsAWorkflowAndReturnsItOnGetAndList() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "Set note on update", WorkflowTriggerType.INSTANCE_UPDATED, null, null,
                List.of(new WorkflowConditionRequest("status", WorkflowConditionOperator.EQUALS, "ACTIVE")),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "notes", "touched")));

        String response = mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.schemaInternalName", is(SCHEMA)))
                .andExpect(jsonPath("$.triggerEventType", is("INSTANCE_UPDATED")))
                .andExpect(jsonPath("$.active", is(true)))
                .andExpect(jsonPath("$.conditions[0].comparisonValue", is("ACTIVE")))
                .andExpect(jsonPath("$.actions[0].value", is("touched")))
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(get("/api/workflows/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Set note on update")));

        mockMvc.perform(get("/api/workflows").param("schemaInternalName", SCHEMA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id", is((int) id)));
    }

    @Test
    void rejectsCreationForUnknownSchema() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                "no_such_schema", "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(), List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsPropertyValueChangedTriggerWithoutTriggerProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, null, null, List.of(), List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsPropertyValueChangedTriggerOnACalculatedProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.PROPERTY_VALUE_CHANGED, "doubleScore", null, List.of(), List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsTriggerPropertyWhenTriggerIsNotPropertyValueChanged() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, "status", null, List.of(), List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsConditionReferencingUnknownProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(new WorkflowConditionRequest("no_such_property", WorkflowConditionOperator.IS_NULL, null)),
                List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsEqualsOperatorOnASelectMultipleProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(new WorkflowConditionRequest("tags", WorkflowConditionOperator.EQUALS, "VIP")),
                List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsContainsOperatorOnANonSelectMultipleProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(new WorkflowConditionRequest("status", WorkflowConditionOperator.CONTAINS, "ACTIVE")),
                List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptsAContainsConditionOnASelectMultipleProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(new WorkflowConditionRequest("tags", WorkflowConditionOperator.CONTAINS, "VIP")),
                List.of());

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.conditions[0].comparisonValue", is("VIP")));
    }

    @Test
    void rejectsUpdatePropertyActionTargetingACalculatedProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "doubleScore", "4")));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsUpdatePropertyActionTargetingAReadOnlyProperty() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "readOnlyNote", "x")));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsUpdatePropertyActionWithAHandlerKeySet() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "notes", "x", "notifySlack", null)));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsUpdatePropertyActionOnAnInstanceDeletedTrigger() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_DELETED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "notes", "x")));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptsACustomActionAndRoundTripsItsHandlerKeyAndActionParams() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null,
                        "notifySlack", Map.of("channel", "#deals"))));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.actions[0].actionType", is("CUSTOM")))
                .andExpect(jsonPath("$.actions[0].handlerKey", is("notifySlack")))
                .andExpect(jsonPath("$.actions[0].actionParams.channel", is("#deals")))
                .andExpect(jsonPath("$.actions[0].targetPropertyInternalName").doesNotExist())
                .andExpect(jsonPath("$.actions[0].value").doesNotExist());
    }

    @Test
    void acceptsACustomActionWithNoActionParams() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "notifySlack", null)));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.actions[0].handlerKey", is("notifySlack")))
                .andExpect(jsonPath("$.actions[0].actionParams").doesNotExist());
    }

    @Test
    void rejectsCustomActionWithoutHandlerKey() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, null, null)));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsCustomActionWithATargetPropertyOrValueSet() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, "notes", null, "notifySlack", null)));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsCustomActionWithAnUnregisteredHandlerKey() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "noSuchHandler", null)));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsCustomActionOnAnInstanceDeletedTrigger() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_DELETED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.CUSTOM, null, null, "notifySlack", null)));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsDuplicateSequenceIndexInActions() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "notes", "a"),
                        new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "score", "1")));

        mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void updatesAWorkflowReplacingConditionsAndActionsAndTogglingActive() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null,
                List.of(new WorkflowConditionRequest("status", WorkflowConditionOperator.EQUALS, "ACTIVE")),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "notes", "a")));
        String response = mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        WorkflowDefinitionUpdateRequest update = new WorkflowDefinitionUpdateRequest(
                "renamed", false,
                List.of(new WorkflowConditionRequest("status", WorkflowConditionOperator.NOT_EQUALS, "INACTIVE")),
                List.of(new WorkflowActionRequest(0, WorkflowActionType.UPDATE_PROPERTY, "notes", "b")),
                0L);

        mockMvc.perform(put("/api/workflows/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("renamed")))
                .andExpect(jsonPath("$.active", is(false)))
                .andExpect(jsonPath("$.conditions[0].operator", is("NOT_EQUALS")))
                .andExpect(jsonPath("$.actions[0].value", is("b")));
    }

    @Test
    void rejectsUpdateWithAStaleVersion() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(), List.of());
        String response = mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        WorkflowDefinitionUpdateRequest staleUpdate = new WorkflowDefinitionUpdateRequest("n2", true, List.of(), List.of(), 99L);

        mockMvc.perform(put("/api/workflows/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(staleUpdate)))
                .andExpect(status().isConflict());
    }

    @Test
    void deletingAWorkflowRemovesIt() throws Exception {
        WorkflowDefinitionCreateRequest create = new WorkflowDefinitionCreateRequest(
                SCHEMA, "n", WorkflowTriggerType.INSTANCE_CREATED, null, null, List.of(), List.of());
        String response = mockMvc.perform(post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(create)))
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(delete("/api/workflows/" + id)).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/workflows/" + id)).andExpect(status().isNotFound());
    }

    private void createProperty(SchemaPropertyCreateRequest request) throws Exception {
        mockMvc.perform(post("/api/metadata/schemas/" + SCHEMA + "/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());
    }

    private SchemaPropertyCreateRequest stringProperty(String displayName, String internalName) {
        return new SchemaPropertyCreateRequest(displayName, internalName, null, null, PropertyType.STRING, null, null, null, null, null, null, null);
    }

    private SchemaPropertyCreateRequest numberProperty(String displayName, String internalName) {
        return new SchemaPropertyCreateRequest(displayName, internalName, null, null, PropertyType.NUMBER, null, null, null, null, null, null, null);
    }
}
