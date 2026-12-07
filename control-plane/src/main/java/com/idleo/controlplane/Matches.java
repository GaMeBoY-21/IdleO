package com.idleo.controlplane;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Text of a request that has to match a regular expression, whole; null passes. Unlike {@code @Pattern} it stays out of the
 * API contract, whose generated clients can't read one (ApiContractTests): the server checks it.
 */
@Documented
@Constraint(validatedBy = Matches.Validator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface Matches {

    String value();

    String message() default "isn't in the right form.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<Matches, String> {

        private Pattern pattern = Pattern.compile("");

        @Override
        public void initialize(Matches rule) {
            pattern = Pattern.compile(rule.value());
        }

        @Override
        public boolean isValid(@Nullable String value, ConstraintValidatorContext context) {
            return value == null || pattern.matcher(value).matches();
        }
    }
}
