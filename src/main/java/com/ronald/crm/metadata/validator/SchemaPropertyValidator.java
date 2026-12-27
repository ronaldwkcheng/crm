package com.ronald.crm.metadata.validator;

import com.ronald.crm.common.exception.ConflictException;
import com.ronald.crm.common.exception.DuplicateInternalNameException;
import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.common.exception.ValidationException;
import com.ronald.crm.metadata.domain.AssociationCardinality;
import com.ronald.crm.metadata.domain.EnumTypeDefinition;
import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.PropertyVisibility;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.domain.SchemaPropertyFormulaDependency;
import com.ronald.crm.metadata.repository.EnumTypeDefinitionRepository;
import com.ronald.crm.metadata.repository.SchemaAssociationRepository;
import com.ronald.crm.metadata.repository.SchemaPropertyFormulaDependencyRepository;
import com.ronald.crm.metadata.repository.SchemaPropertyRepository;
import com.ronald.crm.metadata.service.InstanceExistenceChecker;
import com.ronald.crm.metadata.service.WorkflowReferenceChecker;
import com.ronald.crm.metadata.web.dto.SchemaPropertyCreateRequest;
import com.ronald.crm.metadata.web.dto.SchemaPropertyFormulaDependencyRequest;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SchemaPropertyValidator {

    private static final Pattern CURRENCY_CODE_PATTERN = Pattern.compile("^[A-Z]{3}$");

    /** A CALCULATED property's resultType must be one of these: no SELECT_* (no enum type to validate against)
     *  and no CALCULATED (no chaining — keeps the dependency graph acyclic without needing cycle detection). */
    private static final Set<PropertyType> ALLOWED_RESULT_TYPES = EnumSet.of(
            PropertyType.NUMBER, PropertyType.STRING, PropertyType.DATE, PropertyType.TIME,
            PropertyType.DATETIME, PropertyType.EMAIL, PropertyType.PHONE_NUMBER, PropertyType.CURRENCY);

    private static final SpelExpressionParser EXPRESSION_PARSER = new SpelExpressionParser();

    private final SchemaPropertyRepository schemaPropertyRepository;
    private final EnumTypeDefinitionRepository enumTypeDefinitionRepository;
    private final SchemaAssociationRepository schemaAssociationRepository;
    private final SchemaPropertyFormulaDependencyRepository schemaPropertyFormulaDependencyRepository;
    private final InstanceExistenceChecker instanceExistenceChecker;
    private final WorkflowReferenceChecker workflowReferenceChecker;

    /** The formula-independent fields ({@code resultType}, {@code formulaExpression}, dependencies) resolved for a CALCULATED property. */
    public record ResolvedFormula(PropertyType resultType, String formulaExpression, List<SchemaPropertyFormulaDependency> dependencies) {

        public static ResolvedFormula none() {
            return new ResolvedFormula(null, null, List.of());
        }
    }

    public void validateCreate(SchemaDefinition schema, SchemaPropertyCreateRequest request) {
        if (schemaPropertyRepository.existsBySchemaDefinitionAndInternalName(schema, request.internalName())) {
            throw new DuplicateInternalNameException(
                    "Property already exists on schema '" + schema.getInternalName() + "': " + request.internalName());
        }
    }

    /** For SELECT_SINGLE/SELECT_MULTIPLE properties, requires and resolves the referenced enum type; otherwise rejects one. */
    public EnumTypeDefinition resolveEnumType(PropertyType propertyType, String enumTypeInternalName) {
        boolean isSelect = propertyType == PropertyType.SELECT_SINGLE || propertyType == PropertyType.SELECT_MULTIPLE;
        if (isSelect) {
            if (enumTypeInternalName == null || enumTypeInternalName.isBlank()) {
                throw new ValidationException("enumTypeInternalName is required for " + propertyType + " properties");
            }
            return enumTypeDefinitionRepository.findByInternalName(enumTypeInternalName)
                    .orElseThrow(() -> new NotFoundException("Enum type not found: " + enumTypeInternalName));
        }
        if (enumTypeInternalName != null && !enumTypeInternalName.isBlank()) {
            throw new ValidationException("enumTypeInternalName is only valid for SELECT_SINGLE/SELECT_MULTIPLE properties");
        }
        return null;
    }

    /** For CURRENCY properties, requires and validates an ISO 4217 currency code; otherwise rejects one. */
    public String resolveCurrencyCode(PropertyType propertyType, String currencyCode) {
        if (propertyType == PropertyType.CURRENCY) {
            if (currencyCode == null || !CURRENCY_CODE_PATTERN.matcher(currencyCode).matches()) {
                throw new ValidationException("currencyCode is required for CURRENCY properties and must be a 3-letter ISO 4217 code, e.g. USD");
            }
            return currencyCode;
        }
        if (currencyCode != null && !currencyCode.isBlank()) {
            throw new ValidationException("currencyCode is only valid for CURRENCY properties");
        }
        return null;
    }

    /** CALCULATED properties are always READ_ONLY (an instance write can never set them directly); otherwise defaults to VISIBLE. */
    public PropertyVisibility resolveVisibility(PropertyType propertyType, PropertyVisibility requested) {
        if (propertyType == PropertyType.CALCULATED) {
            if (requested != null && requested != PropertyVisibility.READ_ONLY) {
                throw new ValidationException("CALCULATED properties are always READ_ONLY");
            }
            return PropertyVisibility.READ_ONLY;
        }
        return requested != null ? requested : PropertyVisibility.VISIBLE;
    }

    /** CALCULATED properties are never directly written, so "required on create" is meaningless for them. */
    public boolean resolveRequired(PropertyType propertyType, Boolean requested) {
        if (propertyType == PropertyType.CALCULATED) {
            if (requested != null && requested) {
                throw new ValidationException("required is not applicable to CALCULATED properties");
            }
            return false;
        }
        return requested != null && requested;
    }

    /**
     * For CALCULATED properties, requires and resolves {@code resultType}, {@code formulaExpression} and
     * {@code formulaDependencies}; otherwise rejects all three. Each declared dependency must reference a
     * real, non-CALCULATED property — either directly on {@code schema}, or on the far side of a 1:1
     * association reachable from it — so a CALCULATED property can never (transitively) depend on another
     * CALCULATED property, which keeps the dependency graph acyclic by construction.
     */
    public ResolvedFormula resolveFormula(SchemaDefinition schema, SchemaPropertyCreateRequest request) {
        boolean isCalculated = request.propertyType() == PropertyType.CALCULATED;
        if (!isCalculated) {
            if (request.resultType() != null) {
                throw new ValidationException("resultType is only valid for CALCULATED properties");
            }
            if (request.formulaExpression() != null && !request.formulaExpression().isBlank()) {
                throw new ValidationException("formulaExpression is only valid for CALCULATED properties");
            }
            if (request.formulaDependencies() != null && !request.formulaDependencies().isEmpty()) {
                throw new ValidationException("formulaDependencies is only valid for CALCULATED properties");
            }
            return ResolvedFormula.none();
        }

        List<String> errors = new ArrayList<>();
        if (request.resultType() == null || !ALLOWED_RESULT_TYPES.contains(request.resultType())) {
            errors.add("resultType is required for CALCULATED properties and must be one of " + ALLOWED_RESULT_TYPES);
        }
        if (request.formulaExpression() == null || request.formulaExpression().isBlank()) {
            errors.add("formulaExpression is required for CALCULATED properties");
        } else {
            try {
                EXPRESSION_PARSER.parseExpression(request.formulaExpression());
            } catch (ParseException ex) {
                errors.add("formulaExpression is not a valid expression: " + ex.getSimpleMessage());
            }
        }

        List<SchemaPropertyFormulaDependency> dependencies = new ArrayList<>();
        if (request.formulaDependencies() != null) {
            Set<String> seen = new HashSet<>();
            for (SchemaPropertyFormulaDependencyRequest dependencyRequest : request.formulaDependencies()) {
                try {
                    SchemaPropertyFormulaDependency resolved = resolveDependency(schema, dependencyRequest);
                    if (!seen.add(dedupeKey(resolved))) {
                        errors.add("duplicate formula dependency declared twice: " + dedupeKey(resolved));
                        continue;
                    }
                    dependencies.add(resolved);
                } catch (ValidationException | NotFoundException ex) {
                    errors.add(ex.getMessage());
                }
            }
        }

        if (!errors.isEmpty()) {
            throw new ValidationException("Calculated property formula validation failed", errors);
        }
        return new ResolvedFormula(request.resultType(), request.formulaExpression(), dependencies);
    }

    private SchemaPropertyFormulaDependency resolveDependency(SchemaDefinition schema, SchemaPropertyFormulaDependencyRequest dependencyRequest) {
        SchemaPropertyFormulaDependency dependency = new SchemaPropertyFormulaDependency();
        dependency.setDependencyType(dependencyRequest.type());
        if (dependencyRequest.type() == FormulaDependencyType.PROPERTY) {
            if (dependencyRequest.associationInternalName() != null || dependencyRequest.farSidePropertyInternalName() != null) {
                throw new ValidationException("associationInternalName/farSidePropertyInternalName must not be set for a PROPERTY dependency");
            }
            if (dependencyRequest.propertyInternalName() == null || dependencyRequest.propertyInternalName().isBlank()) {
                throw new ValidationException("propertyInternalName is required for a PROPERTY dependency");
            }
            SchemaProperty referenced = schemaPropertyRepository
                    .findBySchemaDefinitionAndInternalName(schema, dependencyRequest.propertyInternalName())
                    .orElseThrow(() -> new NotFoundException(
                            "Property not found on schema '" + schema.getInternalName() + "': " + dependencyRequest.propertyInternalName()));
            if (referenced.getPropertyType() == PropertyType.CALCULATED) {
                throw new ValidationException(
                        "a CALCULATED property cannot depend on another CALCULATED property: " + dependencyRequest.propertyInternalName());
            }
            dependency.setReferencedProperty(referenced);
            return dependency;
        }

        if (dependencyRequest.propertyInternalName() != null) {
            throw new ValidationException("propertyInternalName must not be set for an ASSOCIATION dependency");
        }
        if (dependencyRequest.associationInternalName() == null || dependencyRequest.associationInternalName().isBlank()
                || dependencyRequest.farSidePropertyInternalName() == null || dependencyRequest.farSidePropertyInternalName().isBlank()) {
            throw new ValidationException("associationInternalName and farSidePropertyInternalName are both required for an ASSOCIATION dependency");
        }
        SchemaAssociation association = schemaAssociationRepository.findByInternalName(dependencyRequest.associationInternalName())
                .orElseThrow(() -> new NotFoundException("Association not found: " + dependencyRequest.associationInternalName()));
        if (association.getCardinality() != AssociationCardinality.ONE_TO_ONE) {
            throw new ValidationException(
                    "only a ONE_TO_ONE association can be a formula dependency (scalar lookup only): " + dependencyRequest.associationInternalName());
        }
        SchemaDefinition farSchema;
        if (association.getSourceSchema().getId().equals(schema.getId())) {
            farSchema = association.getTargetSchema();
        } else if (association.getTargetSchema().getId().equals(schema.getId())) {
            farSchema = association.getSourceSchema();
        } else {
            throw new ValidationException(
                    "association '" + dependencyRequest.associationInternalName() + "' does not connect to schema '" + schema.getInternalName() + "'");
        }
        SchemaProperty farSideProperty = schemaPropertyRepository
                .findBySchemaDefinitionAndInternalName(farSchema, dependencyRequest.farSidePropertyInternalName())
                .orElseThrow(() -> new NotFoundException(
                        "Property not found on schema '" + farSchema.getInternalName() + "': " + dependencyRequest.farSidePropertyInternalName()));
        if (farSideProperty.getPropertyType() == PropertyType.CALCULATED) {
            throw new ValidationException("a CALCULATED property cannot depend on another CALCULATED property across an association: "
                    + dependencyRequest.farSidePropertyInternalName());
        }
        dependency.setReferencedAssociation(association);
        dependency.setFarSideProperty(farSideProperty);
        return dependency;
    }

    private String dedupeKey(SchemaPropertyFormulaDependency dependency) {
        return dependency.getDependencyType() == FormulaDependencyType.PROPERTY
                ? "PROPERTY:" + dependency.getReferencedProperty().getInternalName()
                : "ASSOCIATION:" + dependency.getReferencedAssociation().getInternalName() + ":" + dependency.getFarSideProperty().getInternalName();
    }

    public void validateVersion(SchemaProperty property, Long expectedVersion) {
        if (!property.getVersion().equals(expectedVersion)) {
            throw new ObjectOptimisticLockingFailureException(SchemaProperty.class, property.getId());
        }
    }

    public void validateDelete(SchemaProperty property) {
        if (instanceExistenceChecker.hasPropertyValues(property.getId())) {
            throw new ConflictException(
                    "Cannot delete property '" + property.getInternalName() + "' while instance data exists");
        }
        if (schemaPropertyFormulaDependencyRepository.existsByReferencedProperty(property)
                || schemaPropertyFormulaDependencyRepository.existsByFarSideProperty(property)) {
            throw new ConflictException(
                    "Cannot delete property '" + property.getInternalName() + "' while a CALCULATED property depends on it");
        }
        if (workflowReferenceChecker.isReferencedByAWorkflow(property.getSchemaDefinition().getInternalName(), property.getInternalName())) {
            throw new ConflictException("Cannot delete property '" + property.getInternalName()
                    + "' while a workflow references it (as its trigger property, a condition, or an action target)");
        }
    }
}
