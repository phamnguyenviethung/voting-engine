package io.votee.payment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

import io.votee.platform.PlatformConfiguration;
import io.votee.platform.auth.AuthConfiguration;
import io.votee.platform.internal.InternalAuthConfiguration;

/** payment-service: orders, provider webhooks, chargeback debt, and the PaymentConfirmed event (ADR-0011). */
@SpringBootApplication
@ConfigurationPropertiesScan
@Import({PlatformConfiguration.class, AuthConfiguration.class, InternalAuthConfiguration.class})
public class PaymentApplication {
    public static void main(String[] args) {
        SpringApplication.run(PaymentApplication.class, args);
    }
}
