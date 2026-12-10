package com.ronald.crm.instance.service;

import com.ronald.crm.metadata.domain.FormulaDependencyType;
import com.ronald.crm.metadata.domain.SchemaProperty;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.stereotype.Component;

/**
 * Evaluates a {@code CALCULATED} {@link SchemaProperty}'s {@code formulaExpression} via Spring SpEL,
 * restricted to a {@link SimpleEvaluationContext} built with read-only data binding plus instance-method
 * invocation only -- no {@code new}, no {@code T()}, no bean references reach the expression (see
 * Spring's SpEL security considerations). The expression sees exactly two functions on its root object:
 * {@code prop(name)} for another property on the same instance, and
 * {@code assocProp(association, farSideProperty)} for a scalar lookup across a declared 1:1 association.
 *
 * <p>Both lookups are supplied by the caller rather than resolved here, so this evaluator has no
 * persistence concerns of its own -- {@code InstanceService} wiring (Phase 3/4) supplies functions
 * backed by the instance's in-memory values and {@code InstanceAssociationRepository}. Each function
 * still rejects any name not actually declared in {@code property.getFormulaDependencies()}, independent
 * of what the caller's lookup could itself resolve, so the declared-dependency model stays authoritative
 * and auditable even against a formula crafted to reference something undeclared.
 */
@Component
public class FormulaEvaluationService {

    private static final SpelExpressionParser PARSER = new SpelExpressionParser();

    /**
     * Evaluates {@code property}'s formula. {@code propertyValues} resolves a same-schema
     * {@code prop(name)} dependency to its current, already-decoded value; {@code associationValues}
     * resolves an {@code assocProp(association, farSideProperty)} dependency to the far side's current
     * value, or {@code null} when the association isn't linked for this instance.
     */
    public Object evaluate(SchemaProperty property, Function<String, Object> propertyValues,
                            BiFunction<String, String, Object> associationValues) {
        FormulaRoot root = new FormulaRoot(property, propertyValues, associationValues);
        Expression expression = PARSER.parseExpression(property.getFormulaExpression());
        SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().withInstanceMethods().build();
        return expression.getValue(context, root);
    }

    /** SpEL root object for one evaluation: exposes exactly {@code prop(..)} and {@code assocProp(..)}. */
    public static final class FormulaRoot {

        private final SchemaProperty property;
        private final Function<String, Object> propertyValues;
        private final BiFunction<String, String, Object> associationValues;

        private FormulaRoot(SchemaProperty property, Function<String, Object> propertyValues,
                             BiFunction<String, String, Object> associationValues) {
            this.property = property;
            this.propertyValues = propertyValues;
            this.associationValues = associationValues;
        }

        public Object prop(String propertyInternalName) {
            boolean declared = property.getFormulaDependencies().stream()
                    .anyMatch(dependency -> dependency.getDependencyType() == FormulaDependencyType.PROPERTY
                            && dependency.getReferencedProperty().getInternalName().equals(propertyInternalName));
            if (!declared) {
                throw new IllegalStateException("formula for '" + property.getInternalName()
                        + "' reads undeclared property dependency: " + propertyInternalName);
            }
            return propertyValues.apply(propertyInternalName);
        }

        public Object assocProp(String associationInternalName, String farSidePropertyInternalName) {
            boolean declared = property.getFormulaDependencies().stream()
                    .anyMatch(dependency -> dependency.getDependencyType() == FormulaDependencyType.ASSOCIATION
                            && dependency.getReferencedAssociation().getInternalName().equals(associationInternalName)
                            && dependency.getFarSideProperty().getInternalName().equals(farSidePropertyInternalName));
            if (!declared) {
                throw new IllegalStateException("formula for '" + property.getInternalName()
                        + "' reads undeclared association dependency: " + associationInternalName + "." + farSidePropertyInternalName);
            }
            return associationValues.apply(associationInternalName, farSidePropertyInternalName);
        }
    }
}
