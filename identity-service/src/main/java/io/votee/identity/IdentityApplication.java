package io.votee.identity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

import io.votee.platform.auth.AuthConfiguration;
import io.votee.platform.web.ApiExceptionHandler;
import io.votee.platform.internal.InternalAuthConfiguration;

/** identity-service: accounts, guests, token issuance and the JWKS (ADR-0010). */
@SpringBootApplication
@ConfigurationPropertiesScan
@Import({ApiExceptionHandler.class, AuthConfiguration.class, InternalAuthConfiguration.class})
public class IdentityApplication {
    public static void main(String[] args) {
        SpringApplication.run(IdentityApplication.class, args);
    }
}
