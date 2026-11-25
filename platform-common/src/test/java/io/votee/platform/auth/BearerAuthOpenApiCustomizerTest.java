package io.votee.platform.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;

class BearerAuthOpenApiCustomizerTest {

    private static final AuthProperties PROPS = new AuthProperties(null, null, null, null, null, null,
            List.of("/actuator/**", "/v1/auth/**", "/v1/accounts", "/v3/api-docs*", "/swagger-ui/**"), null, null, null);

    @Test
    void marksGuardedOperationsAndLeavesPublicPathsUnmarked() {
        OpenAPI api = new OpenAPI().paths(new Paths()
                .addPathItem("/v1/auth/login", new PathItem().post(new Operation()))
                .addPathItem("/v1/accounts", new PathItem().post(new Operation()))
                .addPathItem("/v1/accounts/me", new PathItem().get(new Operation())));

        new BearerAuthOpenApiCustomizer(PROPS).customise(api);

        assertThat(api.getPaths().get("/v1/auth/login").getPost().getSecurity()).isNull();
        assertThat(api.getPaths().get("/v1/accounts").getPost().getSecurity()).isNull();
        assertThat(api.getPaths().get("/v1/accounts/me").getGet().getSecurity())
                .extracting(req -> req.keySet().iterator().next())
                .containsExactly(BearerAuthOpenApiCustomizer.SCHEME_NAME);
        assertThat(api.getComponents().getSecuritySchemes()).containsKey(BearerAuthOpenApiCustomizer.SCHEME_NAME);
    }

    @Test
    void neverMarksApiDocumentationItself() {
        OpenAPI api = new OpenAPI().paths(new Paths()
                .addPathItem("/v3/api-docs", new PathItem().get(new Operation())));

        new BearerAuthOpenApiCustomizer(PROPS).customise(api);

        assertThat(api.getPaths().get("/v3/api-docs").getGet().getSecurity()).isNull();
    }
}
