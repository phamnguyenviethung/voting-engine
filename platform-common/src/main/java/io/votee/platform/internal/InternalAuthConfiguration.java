package io.votee.platform.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.ObjectMapper;

/**
 * Import into every service that serves {@code /internal/**} or calls another service's: it closes the internal
 * endpoints behind {@code votee.internal.token} and exposes the token for the clients.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InternalAuthProperties.class)
public class InternalAuthConfiguration {

    @Bean
    FilterRegistrationBean<InternalAuthFilter> internalAuthFilter(InternalAuthProperties props, ObjectMapper mapper) {
        var reg = new FilterRegistrationBean<>(new InternalAuthFilter(props, mapper));
        reg.setOrder(5); // before the Bearer filter (10)
        return reg;
    }
}
