package io.votee.platform.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code votee.internal.token}: the secret that other Votee services (and operators) send in
 * {@link InternalAuthFilter#HEADER} when they call {@code /internal/**}. A service does not start without it.
 */
@ConfigurationProperties("votee.internal")
public record InternalAuthProperties(String token) {

    public InternalAuthProperties {
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("votee.internal.token must be set: /internal/** is closed without it");
        }
    }
}
