package com.ronald.crm.graphql;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises the GraphQL transport end to end over MockMvc (the spring-graphql-test tester isn't
 * auto-configured in this Boot version), mirroring the REST controller tests' style: POST a
 * query/variables payload to {@code /graphql} and assert on the JSON response body.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class GraphQlApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private org.springframework.test.web.servlet.ResultActions graphQl(String query, Map<String, Object> variables) throws Exception {
        Map<String, Object> body = variables == null
                ? Map.of("query", query)
                : Map.of("query", query, "variables", variables);
        return mockMvc.perform(post("/graphql").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    @Test
    void rejectsBeanValidationViolationsOnCreateMutationsAcrossControllers() throws Exception {
        // internalName's @Pattern: REST's POST /api/metadata/schemas rejects this with 400; GraphQL's
        // createSchema must reject it the same way, not silently accept it (the gap this test guards).
        graphQl("mutation { createSchema(input: {displayName: \"X\", internalName: \"1 bad name!\"}) { id } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("BAD_REQUEST")))
                .andExpect(jsonPath("$.errors[0].extensions.details[0]", org.hamcrest.Matchers.containsString("internalName")));

        // WebhookCreateRequest.url's @Pattern, mirroring WebhookControllerTest#rejectsNonHttpUrl.
        graphQl("mutation { createWebhook(input: {eventType: INSTANCE_DELETED, url: \"not-a-url\"}) { id } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("BAD_REQUEST")));

        // EnumTypeCreateRequest.displayName's @NotBlank.
        graphQl("mutation { createEnumType(input: {displayName: \"\", internalName: \"gqlValidationGapEnum\"}) { id } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("BAD_REQUEST")));
    }

    @Test
    void queriesSeededCustomerSchemaWithProperties() throws Exception {
        graphQl("query { schema(internalName: \"customer\") { internalName properties { internalName propertyType } } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.schema.internalName", is("customer")))
                .andExpect(jsonPath("$.data.schema.properties.length()", is(6)));
    }

    @Test
    void createsGetsUpdatesAndSearchesAnInstance() throws Exception {
        String createMutation = "mutation($props: JSON!) { createInstance(schemaInternalName: \"customer\", properties: $props) "
                + "{ id version properties } }";
        Map<String, Object> props = Map.of("firstName", "Grace", "lastName", "Hopper", "email", "grace@example.com");

        String createResponse = graphQl(createMutation, Map.of("props", props))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createInstance.version", is(0)))
                .andExpect(jsonPath("$.data.createInstance.properties.lastName", is("Hopper")))
                .andReturn().getResponse().getContentAsString();

        String id = com.jayway.jsonpath.JsonPath.read(createResponse, "$.data.createInstance.id").toString();

        graphQl("query($id: ID!) { instance(schemaInternalName: \"customer\", id: $id) { id properties } }", Map.of("id", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.instance.properties.firstName", is("Grace")));

        String updateMutation = "mutation($id: ID!, $props: JSON!, $v: Long!) { "
                + "updateInstance(schemaInternalName: \"customer\", id: $id, properties: $props, version: $v) { version properties } }";
        graphQl(updateMutation, Map.of("id", id, "props", Map.of("firstName", "Grace", "lastName", "Murray Hopper"), "v", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updateInstance.version", is(1)))
                .andExpect(jsonPath("$.data.updateInstance.properties.lastName", is("Murray Hopper")));

        String searchQuery = "query { searchInstances(schemaInternalName: \"customer\", "
                + "filters: [{property: \"lastName\", operator: EQ, value: \"Murray Hopper\"}]) { totalElements content { id } } }";
        graphQl(searchQuery, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.searchInstances.totalElements", is(1)));

        // Stale version is rejected as an optimistic-lock conflict, surfaced as a GraphQL error. updateInstance
        // is non-nullable, so the error nulls out the whole response's "data" per GraphQL null-propagation.
        graphQl(updateMutation, Map.of("id", id, "props", Map.of("firstName", "X"), "v", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("CONFLICT")))
                .andExpect(jsonPath("$.data", is(org.hamcrest.Matchers.nullValue())));
    }

    @Test
    void rejectsAPageSizeOverTheConfiguredMaximumOnBothSearchQueries() throws Exception {
        String flatSearch = "query { searchInstances(schemaInternalName: \"customer\", size: 501) { totalElements } }";
        graphQl(flatSearch, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("BAD_REQUEST")))
                .andExpect(jsonPath("$.errors[0].message", org.hamcrest.Matchers.containsString("500")));

        String criteriaSearch = "query { searchInstancesByCriteria(schemaInternalName: \"customer\", size: 501, criteria: { "
                + "type: CONDITION, property: \"lastName\", comparisonOperator: IS_KNOWN }) { totalElements } }";
        graphQl(criteriaSearch, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("BAD_REQUEST")))
                .andExpect(jsonPath("$.errors[0].message", org.hamcrest.Matchers.containsString("500")));
    }

    @Test
    void searchesInstancesByAnAndOrNotCriteriaTreeAndAnAssociatedProperty() throws Exception {
        graphQl("mutation { createInstance(schemaInternalName: \"customer\", "
                        + "properties: {firstName: \"Ada\", lastName: \"Lovelace\", email: \"ada@example.com\"}) { id } }",
                null).andExpect(status().isOk());
        graphQl("mutation { createInstance(schemaInternalName: \"customer\", "
                        + "properties: {firstName: \"Grace\", lastName: \"Hopper\", email: \"grace@example.com\"}) { id } }",
                null).andExpect(status().isOk());

        String groupQuery = "query { searchInstancesByCriteria(schemaInternalName: \"customer\", criteria: { "
                + "type: GROUP, logicalOperator: OR, children: ["
                + "  { type: CONDITION, property: \"lastName\", comparisonOperator: EQ, value: \"lovelace\" },"
                + "  { type: CONDITION, property: \"lastName\", comparisonOperator: EQ, value: \"hopper\" }"
                + "] }) { totalElements content { properties } } }";
        graphQl(groupQuery, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.searchInstancesByCriteria.totalElements", is(2)));

        String notQuery = "query { searchInstancesByCriteria(schemaInternalName: \"customer\", criteria: { "
                + "type: GROUP, logicalOperator: NOT, children: ["
                + "  { type: CONDITION, property: \"lastName\", comparisonOperator: EQ, value: \"hopper\" }"
                + "] }) { content { properties } } }";
        graphQl(notQuery, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.searchInstancesByCriteria.content[*].properties.lastName",
                        org.hamcrest.Matchers.everyItem(is(org.hamcrest.Matchers.not("Hopper")))));

        graphQl("mutation { createSchema(input: {displayName: \"Order\", internalName: \"order_graphql_search_test\"}) { id } }",
                null).andExpect(status().isOk());
        graphQl("mutation { createProperty(schemaInternalName: \"order_graphql_search_test\", "
                        + "input: {displayName: \"Total\", internalName: \"total\", propertyType: NUMBER}) { id } }",
                null).andExpect(status().isOk());
        graphQl("mutation { createAssociation(input: {displayName: \"Customer Orders\", "
                        + "internalName: \"customer_orders_graphql_search_test\", sourceSchemaInternalName: \"customer\", "
                        + "targetSchemaInternalName: \"order_graphql_search_test\", cardinality: ONE_TO_MANY, "
                        + "bidirectional: false, forwardLabel: \"orders\"}) { id } }", null)
                .andExpect(status().isOk());

        String customerId = createInstanceId(Map.of("firstName", "Rae", "lastName", "Rich"), "customer");
        String orderId = createInstanceId(Map.of("total", 1500), "order_graphql_search_test");
        graphQl("mutation($id: ID!, $target: ID!) { linkInstances(schemaInternalName: \"customer\", id: $id, "
                        + "associationInternalName: \"customer_orders_graphql_search_test\", targetInstanceId: $target) }",
                Map.of("id", customerId, "target", orderId))
                .andExpect(status().isOk());

        String associatedQuery = "query { searchInstancesByCriteria(schemaInternalName: \"customer\", criteria: { "
                + "type: CONDITION, property: \"customer_orders_graphql_search_test.total\", comparisonOperator: GT, value: 1000 "
                + "}) { totalElements content { id } } }";
        String response = graphQl(associatedQuery, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.searchInstancesByCriteria.totalElements", is(1)))
                .andReturn().getResponse().getContentAsString();
        String matchedId = com.jayway.jsonpath.JsonPath.read(response, "$.data.searchInstancesByCriteria.content[0].id").toString();
        org.junit.jupiter.api.Assertions.assertEquals(customerId, matchedId);
    }

    @Test
    void aMalformedSearchCriteriaNodeIsReportedAsAValidationError() throws Exception {
        String missingOperator = "query { searchInstancesByCriteria(schemaInternalName: \"customer\", criteria: { "
                + "type: CONDITION, property: \"lastName\" }) { totalElements } }";
        graphQl(missingOperator, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("BAD_REQUEST")));
    }

    @Test
    void registersAWebhookAndReturnsItOnGetAndListThenDeletesIt() throws Exception {
        String createMutation = "mutation { createWebhook(input: {eventType: INSTANCE_CREATED, "
                + "url: \"https://example.com/hooks/graphql-instance-created\", schemaInternalName: \"customer\"}) "
                + "{ id eventType url schemaInternalName } }";
        String createResponse = graphQl(createMutation, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createWebhook.eventType", is("INSTANCE_CREATED")))
                .andExpect(jsonPath("$.data.createWebhook.schemaInternalName", is("customer")))
                .andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(createResponse, "$.data.createWebhook.id").toString();

        graphQl("query($id: ID!) { webhook(id: $id) { id url } }", Map.of("id", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.webhook.url", is("https://example.com/hooks/graphql-instance-created")));

        graphQl("query { webhooks(schemaInternalName: \"customer\") { totalElements content { id } } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.webhooks.totalElements", is(1)));

        graphQl("mutation($id: ID!) { deleteWebhook(id: $id) }", Map.of("id", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleteWebhook", is(true)));
        graphQl("query($id: ID!) { webhook(id: $id) { id } }", Map.of("id", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("NOT_FOUND")));
    }

    @Test
    void rejectsDuplicateWebhookRegistrationAsAConflictError() throws Exception {
        String create = "mutation { createWebhook(input: {eventType: PROPERTY_VALUE_CHANGED, "
                + "url: \"https://example.com/hooks/graphql-dup\"}) { id } }";
        graphQl(create, null).andExpect(status().isOk());
        graphQl(create, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("CONFLICT")));
    }

    @Test
    void linksInstancesAndPaginatesLinkedInstancesQuery() throws Exception {
        graphQl("mutation { createSchema(input: {displayName: \"Note\", internalName: \"note_graphql_assoc_test\"}) { id } }", null)
                .andExpect(status().isOk());
        graphQl("mutation { createAssociation(input: {displayName: \"Customer Notes\", "
                        + "internalName: \"customer_notes_graphql_assoc_test\", sourceSchemaInternalName: \"customer\", "
                        + "targetSchemaInternalName: \"note_graphql_assoc_test\", cardinality: ONE_TO_MANY, "
                        + "bidirectional: false, forwardLabel: \"notes\"}) { id } }", null)
                .andExpect(status().isOk());

        String customerId = createInstanceId(
                Map.of("firstName", "Ada", "lastName", "Lovelace"), "customer");
        String noteOneId = createInstanceId(Map.of(), "note_graphql_assoc_test");
        String noteTwoId = createInstanceId(Map.of(), "note_graphql_assoc_test");

        String linkMutation = "mutation($id: ID!, $target: ID!) { linkInstances(schemaInternalName: \"customer\", id: $id, "
                + "associationInternalName: \"customer_notes_graphql_assoc_test\", targetInstanceId: $target) }";
        graphQl(linkMutation, Map.of("id", customerId, "target", noteOneId)).andExpect(status().isOk());
        graphQl(linkMutation, Map.of("id", customerId, "target", noteTwoId)).andExpect(status().isOk());

        String linkedQuery = "query($id: ID!) { linkedInstances(schemaInternalName: \"customer\", id: $id, "
                + "associationInternalName: \"customer_notes_graphql_assoc_test\", size: 1) { totalElements content { id } } }";
        graphQl(linkedQuery, Map.of("id", customerId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.linkedInstances.totalElements", is(2)))
                .andExpect(jsonPath("$.data.linkedInstances.content.length()", is(1)));
    }

    @Test
    void selfReferencingBidirectionalAssociationNeedsDirectionToDisambiguate() throws Exception {
        graphQl("mutation { createAssociation(input: {displayName: \"Reports To\", "
                        + "internalName: \"reports_to_graphql_self_assoc_test\", sourceSchemaInternalName: \"customer\", "
                        + "targetSchemaInternalName: \"customer\", cardinality: ONE_TO_MANY, bidirectional: true, "
                        + "forwardLabel: \"direct reports\", inverseLabel: \"reports to\"}) { id } }", null)
                .andExpect(status().isOk());

        String manager = createInstanceId(Map.of("firstName", "Mia", "lastName", "Manager"), "customer");
        String report = createInstanceId(Map.of("firstName", "Rae", "lastName", "Report"), "customer");

        String ambiguousLink = "mutation($id: ID!, $target: ID!) { linkInstances(schemaInternalName: \"customer\", id: $id, "
                + "associationInternalName: \"reports_to_graphql_self_assoc_test\", targetInstanceId: $target) }";
        graphQl(ambiguousLink, Map.of("id", manager, "target", report))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("BAD_REQUEST")));

        String forwardLink = "mutation($id: ID!, $target: ID!) { linkInstances(schemaInternalName: \"customer\", id: $id, "
                + "associationInternalName: \"reports_to_graphql_self_assoc_test\", targetInstanceId: $target, direction: FORWARD) }";
        graphQl(forwardLink, Map.of("id", manager, "target", report)).andExpect(status().isOk());

        String inverseQuery = "query($id: ID!) { linkedInstances(schemaInternalName: \"customer\", id: $id, "
                + "associationInternalName: \"reports_to_graphql_self_assoc_test\", direction: INVERSE) { content { id } } }";
        String inverseResponse = graphQl(inverseQuery, Map.of("id", report))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String linkedId = com.jayway.jsonpath.JsonPath.read(inverseResponse, "$.data.linkedInstances.content[0].id").toString();
        org.junit.jupiter.api.Assertions.assertEquals(manager, linkedId);
    }

    @Test
    void deletingAnAssociationWithLinksIsRejectedUnlessCascaded() throws Exception {
        graphQl("mutation { createSchema(input: {displayName: \"Receipt\", internalName: \"receipt_graphql_cascade_test\"}) { id } }", null)
                .andExpect(status().isOk());
        graphQl("mutation { createAssociation(input: {displayName: \"Customer Receipts\", "
                        + "internalName: \"customer_receipts_graphql_cascade_test\", sourceSchemaInternalName: \"customer\", "
                        + "targetSchemaInternalName: \"receipt_graphql_cascade_test\", cardinality: ONE_TO_MANY, "
                        + "bidirectional: false, forwardLabel: \"receipts\"}) { id } }", null)
                .andExpect(status().isOk());

        String customerId = createInstanceId(Map.of("firstName", "Rae", "lastName", "Receipts"), "customer");
        String receiptId = createInstanceId(Map.of(), "receipt_graphql_cascade_test");
        graphQl("mutation($id: ID!, $target: ID!) { linkInstances(schemaInternalName: \"customer\", id: $id, "
                        + "associationInternalName: \"customer_receipts_graphql_cascade_test\", targetInstanceId: $target) }",
                Map.of("id", customerId, "target", receiptId))
                .andExpect(status().isOk());

        graphQl("mutation { deleteAssociation(internalName: \"customer_receipts_graphql_cascade_test\") }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("CONFLICT")));

        graphQl("mutation { deleteAssociation(internalName: \"customer_receipts_graphql_cascade_test\", cascade: true) }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleteAssociation", is(true)));

        graphQl("query { association(internalName: \"customer_receipts_graphql_cascade_test\") { id } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("NOT_FOUND")));
    }

    private String createInstanceId(Map<String, Object> properties, String schemaInternalName) throws Exception {
        String createMutation = "mutation($props: JSON!) { createInstance(schemaInternalName: \"" + schemaInternalName
                + "\", properties: $props) { id } }";
        String response = graphQl(createMutation, Map.of("props", properties))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(response, "$.data.createInstance.id").toString();
    }

    @Test
    void creatingDuplicateSchemaInternalNameIsReportedAsAConflictError() throws Exception {
        graphQl("mutation { createSchema(input: {displayName: \"Customer\", internalName: \"customer\"}) { id } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("CONFLICT")));
    }

    @Test
    void queryingAnUnknownSchemaIsReportedAsNotFound() throws Exception {
        graphQl("query { schema(internalName: \"does_not_exist\") { id } }", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].extensions.classification", is("NOT_FOUND")))
                .andExpect(jsonPath("$.errors[0].message", notNullValue()));
    }
}
