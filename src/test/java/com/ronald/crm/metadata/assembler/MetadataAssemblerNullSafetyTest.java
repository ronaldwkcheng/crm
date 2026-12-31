package com.ronald.crm.metadata.assembler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.ronald.crm.metadata.domain.EnumTypeDefinition;
import com.ronald.crm.metadata.domain.EnumValueDefinition;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.domain.SchemaPropertyFormulaDependency;
import com.ronald.crm.metadata.validator.SchemaPropertyValidator.ResolvedFormula;
import com.ronald.crm.metadata.web.dto.EnumTypeUpdateRequest;
import com.ronald.crm.metadata.web.dto.EnumValueCreateRequest;
import com.ronald.crm.metadata.web.dto.EnumValueUpdateRequest;
import com.ronald.crm.metadata.web.dto.SchemaAssociationUpdateRequest;
import com.ronald.crm.metadata.web.dto.SchemaDefinitionUpdateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyUpdateRequest;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MetadataAssemblerNullSafetyTest {

    private final EnumValueAssembler enumValues = new EnumValueAssembler();
    private final EnumTypeAssembler enumTypes = new EnumTypeAssembler(enumValues);
    private final SchemaAssociationAssembler associations = new SchemaAssociationAssembler();
    private final SchemaPropertyAssembler properties = new SchemaPropertyAssembler();
    private final SchemaDefinitionAssembler schemas = new SchemaDefinitionAssembler(properties);

    @Test
    void nullInputMapsToNull() {
        assertThat(enumValues.toEntity(new EnumTypeDefinition(), null)).isNull();
        assertThat(enumValues.toResponse(null)).isNull();
        assertThat(enumTypes.toEntity(null)).isNull();
        assertThat(enumTypes.toResponse(null)).isNull();
        assertThat(associations.toEntity(null, null, null, null)).isNull();
        assertThat(associations.toResponse(null)).isNull();
        assertThat(properties.toEntity(null, null, null, null, false, null)).isNull();
        assertThat(properties.toResponse(null)).isNull();
        assertThat(schemas.toEntity(null)).isNull();
        assertThat(schemas.toResponse(null)).isNull();
    }

    @Test
    void updateWithANullEntityDoesNothing() {
        assertThatCode(() -> {
            enumValues.updateEntity(null, new EnumValueUpdateRequest("Label", 1, 0L));
            enumTypes.updateEntity(null, new EnumTypeUpdateRequest("Name", null, null, 0L));
            associations.updateEntity(null, new SchemaAssociationUpdateRequest("Name", null, null, "label", null, 0L), null);
            properties.updateEntity(null, new SchemaPropertyUpdateRequest("Name", null, null, PropertyVisibility.VISIBLE, true, 0L));
            schemas.updateEntity(null, new SchemaDefinitionUpdateRequest("Name", null, null, 0L));
        }).doesNotThrowAnyException();
    }

    @Test
    void updateWithANullRequestLeavesTheEntityUnchanged() {
        EnumValueDefinition value = new EnumValueDefinition();
        value.setItemLabel("before");
        EnumTypeDefinition enumType = new EnumTypeDefinition();
        enumType.setDisplayName("before");
        SchemaAssociation association = new SchemaAssociation();
        association.setInverseLabel("before");
        SchemaProperty property = new SchemaProperty();
        property.setDisplayName("before");
        SchemaDefinition schema = new SchemaDefinition();
        schema.setDisplayName("before");

        enumValues.updateEntity(value, null);
        enumTypes.updateEntity(enumType, null);
        associations.updateEntity(association, null, "after");
        properties.updateEntity(property, null);
        schemas.updateEntity(schema, null);

        assertThat(value.getItemLabel()).isEqualTo("before");
        assertThat(enumType.getDisplayName()).isEqualTo("before");
        assertThat(association.getInverseLabel()).isEqualTo("before");
        assertThat(property.getDisplayName()).isEqualTo("before");
        assertThat(schema.getDisplayName()).isEqualTo("before");
    }

    @Test
    void nullCollectionsBecomeEmptyLists() {
        EnumTypeDefinition enumType = new EnumTypeDefinition();
        enumType.setValues(null);
        SchemaDefinition schema = new SchemaDefinition();
        schema.setProperties(null);
        SchemaProperty property = new SchemaProperty();
        property.setFormulaDependencies(null);

        assertThat(enumTypes.toResponse(enumType).values()).isEmpty();
        assertThat(schemas.toResponse(schema).properties()).isEmpty();
        assertThat(properties.toResponse(property).formulaDependencies()).isEmpty();
    }

    @Test
    void nullElementsAreSkipped() {
        EnumTypeDefinition enumType = new EnumTypeDefinition();
        enumType.setValues(Arrays.asList(null, new EnumValueDefinition()));
        SchemaDefinition schema = new SchemaDefinition();
        schema.setProperties(Arrays.asList(null, new SchemaProperty()));
        SchemaProperty property = new SchemaProperty();
        property.setFormulaDependencies(Arrays.asList(null, new SchemaPropertyFormulaDependency()));

        assertThat(enumTypes.toResponse(enumType).values()).hasSize(1);
        assertThat(schemas.toResponse(schema).properties()).hasSize(1);
        assertThat(properties.toResponse(property).formulaDependencies()).hasSize(1);
    }

    @Test
    void associationWithoutSchemasMapsTheirNamesToNull() {
        var response = associations.toResponse(new SchemaAssociation());

        assertThat(response.sourceSchemaInternalName()).isNull();
        assertThat(response.targetSchemaInternalName()).isNull();
    }

    @Test
    void propertyWithoutAFormulaHasNoDependencies() {
        assertThat(properties.toEntity(null, propertyRequest(), null, null, false, null)
                .getFormulaDependencies()).isEmpty();
        assertThat(properties.toEntity(null, propertyRequest(), null, null, false, new ResolvedFormula(null, null, null))
                .getFormulaDependencies()).isEmpty();
    }

    @Test
    void formulaDependenciesPointBackToTheirProperty() {
        SchemaPropertyFormulaDependency dependency = new SchemaPropertyFormulaDependency();

        SchemaProperty property = properties.toEntity(null, propertyRequest(), null, null, false,
                new ResolvedFormula(PropertyType.NUMBER, "a", Arrays.asList(null, dependency)));

        assertThat(property.getFormulaDependencies()).containsExactly(dependency);
        assertThat(dependency.getProperty()).isSameAs(property);
    }

    @Test
    void nullNumbersAndFlagsFallBackInsteadOfUnboxing() {
        SchemaProperty property = new SchemaProperty();
        property.setRequired(true);
        properties.updateEntity(property, new SchemaPropertyUpdateRequest("Name", null, null, PropertyVisibility.VISIBLE, null, 0L));
        assertThat(property.isRequired()).isTrue();

        assertThat(enumValues.toEntity(null, new EnumValueCreateRequest("Label", "value", null)).getDisplayOrder()).isZero();

        EnumValueDefinition value = new EnumValueDefinition();
        value.setDisplayOrder(null);
        enumValues.updateEntity(value, new EnumValueUpdateRequest("Label", null, 0L));
        assertThat(value.getDisplayOrder()).isNull();
    }

    private static SchemaPropertyCreateRequest propertyRequest() {
        return new SchemaPropertyCreateRequest(
                "Name", "name", null, null, PropertyType.STRING, null, null, null, null, null, null, null);
    }
}
