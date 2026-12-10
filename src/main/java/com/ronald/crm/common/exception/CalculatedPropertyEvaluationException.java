package com.ronald.crm.common.exception;

/**
 * A CALCULATED property's formula failed while actually being evaluated for an instance -- almost
 * always because the formula reads a {@code prop(...)}/{@code assocProp(...)} dependency that wasn't
 * declared in its {@code formulaDependencies}, since {@code formulaExpression} is only syntax-checked
 * (parsed, not evaluated) when the property is created. Declared separately from the generic
 * {@link org.springframework.expression.ExpressionException} it wraps so {@code GlobalExceptionHandler}
 * doesn't need to depend on Spring's SpEL exception hierarchy.
 */
public class CalculatedPropertyEvaluationException extends RuntimeException {
    public CalculatedPropertyEvaluationException(String message, Throwable cause) {
        super(message, cause);
    }
}
