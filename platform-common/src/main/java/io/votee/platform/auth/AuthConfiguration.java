package io.votee.platform.auth;

import java.time.Clock;
import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import tools.jackson.databind.ObjectMapper;

/**
 * Import into a service that authenticates callers with identity-service tokens. A service that
 * issues the tokens itself supplies its own {@link JwkSetSource} bean; otherwise the keys come from
 * {@code votee.auth.jwks-url} or an inline {@code votee.auth.jwks}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfiguration {

    /**
     * Uses the {@link JwkSetSource} bean of the service if there is one (identity-service reads its
     * own keys); otherwise the keys come from {@code votee.auth.jwks-url} or an inline {@code votee.auth.jwks}.
     */
    @Bean
    JwtVerifier jwtVerifier(ObjectProvider<JwkSetSource> local, AuthProperties props) {
        JwkSetSource keys = local.getIfAvailable(() -> configuredSource(props));
        return new JwtVerifier(keys, props.issuer(), props.audience(), Clock.systemUTC(), props.skew());
    }

    private static JwkSetSource configuredSource(AuthProperties props) {
        if (props.jwks() != null && !props.jwks().isBlank()) return StaticJwkSetSource.parse(props.jwks());
        if (props.jwksUrl() == null || props.jwksUrl().isBlank()) {
            throw new IllegalStateException("votee.auth.jwks-url (or votee.auth.jwks) must be set");
        }
        return new RemoteJwkSetSource(props.jwksUrl(), props.jwksTtl(), java.time.Duration.ofSeconds(10));
    }

    @Bean
    FilterRegistrationBean<BearerAuthFilter> bearerAuthFilter(JwtVerifier verifier, AuthProperties props, ObjectMapper mapper) {
        var reg = new FilterRegistrationBean<>(new BearerAuthFilter(verifier, props, mapper));
        reg.setOrder(10);
        return reg;
    }

    @Bean
    WebMvcConfigurer callerResolverConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(new CallerArgumentResolver());
            }
        };
    }
}
