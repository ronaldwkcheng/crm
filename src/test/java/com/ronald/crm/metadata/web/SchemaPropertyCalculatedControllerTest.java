package com.ronald.crm.metadata.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.web.dto.SchemaAssociationCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyFormulaDependencyRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SchemaPropertyCalculatedControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void calculatedPropertyWithPropertyDependenciesIsCreatedReadOnly() throws Exception {
        createSchema("deal_calc_test");
        createProperty("deal_calc_test", new SchemaPropertyCreateRequest(
                "Amount", "amount", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));
        createProperty("deal_calc_test", new SchemaPropertyCreateRequest(
                "Discount", "discount", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));

        SchemaPropertyCreateRequest netAmount = new SchemaPropertyCreateRequest(
                "Net Amount", "netAmount", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "amount - discount",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "amount", null, null),
                        new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "discount", null, null)));

        mockMvc.perform(post("/api/metadata/schemas/deal_calc_test/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(netAmount)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.propertyType", org.hamcrest.Matchers.is("CALCULATED")))
                .andExpect(jsonPath("$.resultType", org.hamcrest.Matchers.is("NUMBER")))
                .andExpect(jsonPath("$.visibility", org.hamcrest.Matchers.is("READ_ONLY")))
                .andExpect(jsonPath("$.required", org.hamcrest.Matchers.is(false)))
                .andExpect(jsonPath("$.formulaExpression", org.hamcrest.Matchers.is("amount - discount")))
                .andExpect(jsonPath("$.formulaDependencies", org.hamcrest.Matchers.hasSize(2)));
    }

    @Test
    void calculatedPropertyWithOneToOneAssociationDependencyIsCreated() throws Exception {
        createSchema("profile_calc_test");
        SchemaAssociationCreateRequest association = new SchemaAssociationCreateRequest(
                "Customer Profile Calc", "customer_profile_calc_test", null, null,
                "customer", "profile_calc_test", AssociationCardinality.ONE_TO_ONE, false, "profile", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(association)))
                .andExpect(status().isCreated());

        SchemaPropertyCreateRequest greeting = new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING, "'Hello ' + firstName",
                List.of(new SchemaPropertyFormulaDependencyRequest(
                        FormulaDependencyType.ASSOCIATION, null, "customer_profile_calc_test", "firstName")));

        mockMvc.perform(post("/api/metadata/schemas/profile_calc_test/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(greeting)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.formulaDependencies[0].type", org.hamcrest.Matchers.is("ASSOCIATION")))
                .andExpect(jsonPath("$.formulaDependencies[0].associationInternalName", org.hamcrest.Matchers.is("customer_profile_calc_test")))
                .andExpect(jsonPath("$.formulaDependencies[0].farSidePropertyInternalName", org.hamcrest.Matchers.is("firstName")));
    }

    @Test
    void calculatedPropertyRejectsNonOneToOneAssociationDependency() throws Exception {
        createSchema("order_calc_test");
        SchemaAssociationCreateRequest association = new SchemaAssociationCreateRequest(
                "Customer Orders Calc", "customer_orders_calc_test", null, null,
                "customer", "order_calc_test", AssociationCardinality.ONE_TO_MANY, false, "orders", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(association)))
                .andExpect(status().isCreated());

        SchemaPropertyCreateRequest invalid = new SchemaPropertyCreateRequest(
                "Owner Name", "ownerName", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING, "firstName",
                List.of(new SchemaPropertyFormulaDependencyRequest(
                        FormulaDependencyType.ASSOCIATION, null, "customer_orders_calc_test", "firstName")));

        mockMvc.perform(post("/api/metadata/schemas/order_calc_test/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void calculatedPropertyRejectsSelectResultType() throws Exception {
        createSchema("select_result_calc_test");

        SchemaPropertyCreateRequest invalid = new SchemaPropertyCreateRequest(
                "Bad", "bad", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.SELECT_SINGLE, "'x'", List.of());

        mockMvc.perform(post("/api/metadata/schemas/select_result_calc_test/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void calculatedPropertyCannotDependOnAnotherCalculatedProperty() throws Exception {
        createSchema("chained_calc_test");
        createProperty("chained_calc_test", new SchemaPropertyCreateRequest(
                "First", "first", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "1", List.of()));

        SchemaPropertyCreateRequest invalid = new SchemaPropertyCreateRequest(
                "Second", "second", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "first + 1",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "first", null, null)));

        mockMvc.perform(post("/api/metadata/schemas/chained_calc_test/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void calculatedPropertyIsAlwaysReadOnlyEvenIfRequestedOtherwise() throws Exception {
        createSchema("visibility_calc_test");

        SchemaPropertyCreateRequest invalid = new SchemaPropertyCreateRequest(
                "Bad", "bad", null, null, PropertyType.CALCULATED, PropertyVisibility.VISIBLE, null, null, null,
                PropertyType.NUMBER, "1", List.of());

        mockMvc.perform(post("/api/metadata/schemas/visibility_calc_test/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void nonCalculatedPropertyRejectsFormulaFields() throws Exception {
        createSchema("non_calc_formula_test");

        SchemaPropertyCreateRequest invalid = new SchemaPropertyCreateRequest(
                "Bad", "bad", null, null, PropertyType.STRING, null, null, null, null,
                null, "1 + 1", null);

        mockMvc.perform(post("/api/metadata/schemas/non_calc_formula_test/properties").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletingAPropertyReferencedByAFormulaIsBlocked() throws Exception {
        createSchema("delete_guard_calc_test");
        createProperty("delete_guard_calc_test", new SchemaPropertyCreateRequest(
                "Amount", "amount", null, null, PropertyType.NUMBER, null, null, null, null, null, null, null));
        createProperty("delete_guard_calc_test", new SchemaPropertyCreateRequest(
                "Doubled", "doubled", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.NUMBER, "amount * 2",
                List.of(new SchemaPropertyFormulaDependencyRequest(FormulaDependencyType.PROPERTY, "amount", null, null))));

        mockMvc.perform(delete("/api/metadata/schemas/delete_guard_calc_test/properties/amount"))
                .andExpect(status().isConflict());
    }

    @Test
    void deletingAnAssociationReferencedByAFormulaIsBlocked() throws Exception {
        createSchema("assoc_delete_guard_calc_test");
        SchemaAssociationCreateRequest association = new SchemaAssociationCreateRequest(
                "Customer Assoc Delete Guard", "customer_assoc_delete_guard_calc_test", null, null,
                "customer", "assoc_delete_guard_calc_test", AssociationCardinality.ONE_TO_ONE, false, "profile", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(association)))
                .andExpect(status().isCreated());

        createProperty("assoc_delete_guard_calc_test", new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING, "'Hello ' + firstName",
                List.of(new SchemaPropertyFormulaDependencyRequest(
                        FormulaDependencyType.ASSOCIATION, null, "customer_assoc_delete_guard_calc_test", "firstName"))));

        mockMvc.perform(delete("/api/metadata/associations/customer_assoc_delete_guard_calc_test"))
                .andExpect(status().isConflict());
    }

    @Test
    void deletingTheFarSidePropertyItselfReferencedByAnAssociationFormulaIsBlocked() throws Exception {
        createSchema("far_side_delete_guard_calc_test");
        SchemaAssociationCreateRequest association = new SchemaAssociationCreateRequest(
                "Customer Far Side Delete Guard", "customer_far_side_delete_guard_calc_test", null, null,
                "customer", "far_side_delete_guard_calc_test", AssociationCardinality.ONE_TO_ONE, false, "profile", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(association)))
                .andExpect(status().isCreated());

        createProperty("far_side_delete_guard_calc_test", new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING, "'Hello ' + firstName",
                List.of(new SchemaPropertyFormulaDependencyRequest(
                        FormulaDependencyType.ASSOCIATION, null, "customer_far_side_delete_guard_calc_test", "firstName"))));

        // Not the association itself (covered above) but the literal far-side property a formula
        // reads across it -- the guard shared with the same-schema PROPERTY case
        // (SchemaPropertyValidator checks existsByReferencedProperty OR existsByFarSideProperty).
        mockMvc.perform(delete("/api/metadata/schemas/customer/properties/firstName"))
                .andExpect(status().isConflict());
    }

    @Test
    void cascadeDeletingASchemaWhoseOwnPropertyIsAFarSideFormulaDependencyOfAnotherSchemaIsBlocked() throws Exception {
        createSchema("cascade_far_side_delete_guard_calc_test");
        SchemaAssociationCreateRequest association = new SchemaAssociationCreateRequest(
                "Customer Cascade Far Side Delete Guard", "customer_cascade_far_side_delete_guard_calc_test", null, null,
                "customer", "cascade_far_side_delete_guard_calc_test", AssociationCardinality.ONE_TO_ONE, false, "profile", null);
        mockMvc.perform(post("/api/metadata/associations").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(association)))
                .andExpect(status().isCreated());

        createProperty("cascade_far_side_delete_guard_calc_test", new SchemaPropertyCreateRequest(
                "Greeting", "greeting", null, null, PropertyType.CALCULATED, null, null, null, null,
                PropertyType.STRING, "'Hello ' + firstName",
                List.of(new SchemaPropertyFormulaDependencyRequest(
                        FormulaDependencyType.ASSOCIATION, null, "customer_cascade_far_side_delete_guard_calc_test", "firstName"))));

        // Regression test for a bug found and fixed alongside phase 3: cascade-deleting "customer"
        // (which owns "firstName", the far-side property a CALCULATED property on a different,
        // undeleted schema still depends on) must be blocked with a clean 409, not bypass the guard
        // and hit a raw FK violation.
        mockMvc.perform(delete("/api/metadata/schemas/customer?cascade=true"))
                .andExpect(status().isConflict());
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
}
