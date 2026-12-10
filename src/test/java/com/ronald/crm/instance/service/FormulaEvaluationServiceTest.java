package com.ronald.crm.instance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.PropertyType;
import com.ronald.crm.metadata.domain.SchemaAssociation;
import com.ronald.crm.metadata.domain.SchemaProperty;
import com.ronald.crm.metadata.domain.SchemaPropertyFormulaDependency;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.expression.EvaluationException;

class FormulaEvaluationServiceTest {

    private final FormulaEvaluationService service = new FormulaEvaluationService();

    @Test
    void evaluatesSameInstancePropertyDependency() {
        SchemaProperty property = calculatedProperty("net_amount", "prop('amount') - prop('discount')",
                propertyDependency("amount"), propertyDependency("discount"));

        Object result = service.evaluate(property,
                name -> switch (name) {
                    case "amount" -> new BigDecimal("100");
                    case "discount" -> new BigDecimal("20");
                    default -> throw new AssertionError("unexpected property lookup: " + name);
                },
                (assoc, farProp) -> {
                    throw new AssertionError("no association lookup expected");
                });

        assertThat(result).isEqualTo(new BigDecimal("80"));
    }

    @Test
    void evaluatesAssociationScalarLookupDependency() {
        SchemaProperty property = calculatedProperty("greeting", "'Hello ' + assocProp('customer_profile', 'firstName')",
                associationDependency("customer_profile", "firstName"));

        Object result = service.evaluate(property,
                name -> {
                    throw new AssertionError("no property lookup expected");
                },
                (assoc, farProp) -> "customer_profile".equals(assoc) && "firstName".equals(farProp) ? "Ada" : null);

        assertThat(result).isEqualTo("Hello Ada");
    }

    @Test
    void treatsAbsentPropertyValueAsNullRatherThanThrowing() {
        SchemaProperty property = calculatedProperty("effective_amount",
                "prop('discount') == null ? prop('amount') : prop('amount') - prop('discount')",
                propertyDependency("amount"), propertyDependency("discount"));

        Object result = service.evaluate(property,
                name -> "amount".equals(name) ? new BigDecimal("100") : null,
                (assoc, farProp) -> {
                    throw new AssertionError("no association lookup expected");
                });

        assertThat(result).isEqualTo(new BigDecimal("100"));
    }

    @Test
    void treatsUnlinkedAssociationAsNullRatherThanThrowing() {
        SchemaProperty property = calculatedProperty("greeting",
                "assocProp('customer_profile', 'firstName') == null ? 'Guest' : assocProp('customer_profile', 'firstName')",
                associationDependency("customer_profile", "firstName"));

        Object result = service.evaluate(property,
                name -> {
                    throw new AssertionError("no property lookup expected");
                },
                (assoc, farProp) -> null);

        assertThat(result).isEqualTo("Guest");
    }

    @Test
    void rejectsUndeclaredPropertyDependency() {
        SchemaProperty property = calculatedProperty("leak", "prop('secret')");

        assertThatThrownBy(() -> service.evaluate(property, name -> "x", (assoc, farProp) -> null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("secret");
    }

    @Test
    void rejectsUndeclaredAssociationDependency() {
        SchemaProperty property = calculatedProperty("leak", "assocProp('other_association', 'secret')");

        assertThatThrownBy(() -> service.evaluate(property, name -> null, (assoc, farProp) -> "x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("other_association");
    }

    @Test
    void rejectsTypeReferenceEscape() {
        SchemaProperty property = calculatedProperty("leak", "T(java.lang.System).currentTimeMillis()");

        assertThatThrownBy(() -> service.evaluate(property, name -> null, (assoc, farProp) -> null))
                .isInstanceOf(EvaluationException.class);
    }

    @Test
    void rejectsConstructorEscape() {
        SchemaProperty property = calculatedProperty("leak", "new java.lang.StringBuilder('x').toString()");

        assertThatThrownBy(() -> service.evaluate(property, name -> null, (assoc, farProp) -> null))
                .isInstanceOf(EvaluationException.class);
    }

    @Test
    void rejectsBeanReferenceEscape() {
        SchemaProperty property = calculatedProperty("leak", "@someBean");

        assertThatThrownBy(() -> service.evaluate(property, name -> null, (assoc, farProp) -> null))
                .isInstanceOf(EvaluationException.class);
    }

    private SchemaProperty calculatedProperty(String internalName, String formula, SchemaPropertyFormulaDependency... dependencies) {
        SchemaProperty property = new SchemaProperty();
        property.setInternalName(internalName);
        property.setDisplayName(internalName);
        property.setPropertyType(PropertyType.CALCULATED);
        property.setFormulaExpression(formula);
        for (SchemaPropertyFormulaDependency dependency : dependencies) {
            property.getFormulaDependencies().add(dependency);
        }
        return property;
    }

    private SchemaPropertyFormulaDependency propertyDependency(String referencedPropertyInternalName) {
        SchemaPropertyFormulaDependency dependency = new SchemaPropertyFormulaDependency();
        dependency.setDependencyType(FormulaDependencyType.PROPERTY);
        SchemaProperty referenced = new SchemaProperty();
        referenced.setInternalName(referencedPropertyInternalName);
        dependency.setReferencedProperty(referenced);
        return dependency;
    }

    private SchemaPropertyFormulaDependency associationDependency(String associationInternalName, String farSidePropertyInternalName) {
        SchemaPropertyFormulaDependency dependency = new SchemaPropertyFormulaDependency();
        dependency.setDependencyType(FormulaDependencyType.ASSOCIATION);
        SchemaAssociation association = new SchemaAssociation();
        association.setInternalName(associationInternalName);
        dependency.setReferencedAssociation(association);
        SchemaProperty farSideProperty = new SchemaProperty();
        farSideProperty.setInternalName(farSidePropertyInternalName);
        dependency.setFarSideProperty(farSideProperty);
        return dependency;
    }
}
