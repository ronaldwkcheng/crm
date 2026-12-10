package com.ronald.crm.metadata.assembler;

import com.ronald.crm.metadata.domain.EnumTypeDefinition;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.domain.SchemaPropertyFormulaDependency;
import com.ronald.crm.metadata.validator.SchemaPropertyValidator.ResolvedFormula;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyFormulaDependencyResponse;
import com.ronald.crm.metadata.web.dto.SchemaPropertyResponse;
import com.ronald.crm.metadata.web.dto.SchemaPropertyUpdateRequest;
import org.springframework.stereotype.Component;

@Component
public class SchemaPropertyAssembler {

    public SchemaProperty toEntity(SchemaDefinition schema, SchemaPropertyCreateRequest request, EnumTypeDefinition enumType,
                                    PropertyVisibility resolvedVisibility, boolean resolvedRequired, ResolvedFormula formula) {
        SchemaProperty property = new SchemaProperty();
        property.setSchemaDefinition(schema);
        property.setDisplayName(request.displayName());
        property.setInternalName(request.internalName());
        property.setSummary(request.summary());
        property.setDescription(request.description());
        property.setPropertyType(request.propertyType());
        property.setVisibility(resolvedVisibility);
        property.setEnumTypeDefinition(enumType);
        property.setCurrencyCode(request.currencyCode());
        property.setRequired(resolvedRequired);
        property.setResultType(formula.resultType());
        property.setFormulaExpression(formula.formulaExpression());
        for (SchemaPropertyFormulaDependency dependency : formula.dependencies()) {
            dependency.setProperty(property);
        }
        property.setFormulaDependencies(formula.dependencies());
        return property;
    }

    public void updateEntity(SchemaProperty property, SchemaPropertyUpdateRequest request) {
        property.setDisplayName(request.displayName());
        property.setSummary(request.summary());
        property.setDescription(request.description());
        property.setVisibility(request.visibility());
        property.setRequired(request.required());
    }

    public SchemaPropertyResponse toResponse(SchemaProperty property) {
        EnumTypeDefinition enumType = property.getEnumTypeDefinition();
        return new SchemaPropertyResponse(
                property.getId(),
                property.getDisplayName(),
                property.getInternalName(),
                property.getSummary(),
                property.getDescription(),
                property.getCreatedDate(),
                property.getLastUpdatedDate(),
                property.getVersion(),
                property.getPropertyType(),
                property.getVisibility(),
                enumType != null ? enumType.getInternalName() : null,
                property.getCurrencyCode(),
                property.isRequired(),
                property.getResultType(),
                property.getFormulaExpression(),
                property.getFormulaDependencies().stream().map(this::toDependencyResponse).toList());
    }

    private SchemaPropertyFormulaDependencyResponse toDependencyResponse(SchemaPropertyFormulaDependency dependency) {
        return new SchemaPropertyFormulaDependencyResponse(
                dependency.getDependencyType(),
                dependency.getReferencedProperty() != null ? dependency.getReferencedProperty().getInternalName() : null,
                dependency.getReferencedAssociation() != null ? dependency.getReferencedAssociation().getInternalName() : null,
                dependency.getFarSideProperty() != null ? dependency.getFarSideProperty().getInternalName() : null);
    }
}
