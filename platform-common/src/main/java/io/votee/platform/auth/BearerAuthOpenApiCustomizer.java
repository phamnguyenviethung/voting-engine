package io.votee.platform.auth;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.util.AntPathMatcher;

/**
 * Marks every operation that {@link BearerAuthFilter} guards with the bearer security scheme. Paths
 * matching {@code votee.auth.public-paths} are left unmarked, so the documentation follows the same
 * rule the filter applies at runtime.
 */
public class BearerAuthOpenApiCustomizer implements OpenApiCustomizer {
    public static final String SCHEME_NAME = "bearerAuth";

    private final AuthProperties props;
    private final AntPathMatcher matcher = new AntPathMatcher();

    public BearerAuthOpenApiCustomizer(AuthProperties props) {
        this.props = props;
    }

    @Override
    public void customise(OpenAPI openApi) {
        Components components = openApi.getComponents() == null ? new Components() : openApi.getComponents();
        openApi.setComponents(components.addSecuritySchemes(SCHEME_NAME,
                new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));
        if (openApi.getPaths() == null) return;
        openApi.getPaths().forEach((path, item) -> {
            if (isPublic(path)) return;
            item.readOperations().forEach(op -> op.addSecurityItem(new SecurityRequirement().addList(SCHEME_NAME)));
        });
    }

    private boolean isPublic(String path) {
        return props.publicPaths().stream().anyMatch(pattern -> matcher.match(pattern, path));
    }
}
