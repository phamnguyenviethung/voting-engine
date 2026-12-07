package io.votee.credit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

import io.votee.platform.PlatformConfiguration;
import io.votee.platform.auth.AuthConfiguration;
import io.votee.platform.internal.InternalAuthConfiguration;

/** credit-service: credit accounts, reservations for paid votes, and the credit ledger. */
@SpringBootApplication
@ConfigurationPropertiesScan
@Import({PlatformConfiguration.class, AuthConfiguration.class, InternalAuthConfiguration.class})
public class CreditApplication {
    public static void main(String[] args) {
        SpringApplication.run(CreditApplication.class, args);
    }
}
