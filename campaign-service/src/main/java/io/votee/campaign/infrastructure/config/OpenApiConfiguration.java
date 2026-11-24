package io.votee.campaign.infrastructure.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** API documentation at /v3/api-docs and /swagger-ui/index.html. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

    @Bean
    OpenAPI openApi() {
        return new OpenAPI().info(new Info()
                .title("Votee campaign-service API")
                .version("0.1.0-SNAPSHOT")
                .description("Campaigns, candidates, rule sets, lifecycle and vote packages. Requires an ADMIN access token."));
    }
}
