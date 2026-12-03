package io.votee.payment.infrastructure.config;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.Conditional;

/** The annotated bean exists only when the named payment provider is enabled ({@code votee.payment.enabled-providers}). */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Conditional(PaymentProviderCondition.class)
public @interface ConditionalOnPaymentProvider {
    String value();
}
