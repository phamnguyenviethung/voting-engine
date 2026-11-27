package io.votee.identity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

import io.votee.platform.auth.AuthConfiguration;
import io.votee.platform.web.ApiExceptionHandler;
import io.votee.platform.internal.InternalAuthConfiguration;

/** identity-service: accounts, token issuance and the JWKS. */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
@Import({ApiExceptionHandler.class, AuthConfiguration.class, InternalAuthConfiguration.class})
public class IdentityApplication {
    public static void main(String[] args) {
        SpringApplication.run(IdentityApplication.class, args);
    }
}
