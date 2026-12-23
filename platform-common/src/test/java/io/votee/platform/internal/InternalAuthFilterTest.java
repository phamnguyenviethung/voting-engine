package io.votee.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import tools.jackson.databind.json.JsonMapper;

class InternalAuthFilterTest {

    private final InternalAuthFilter filter = new InternalAuthFilter(new InternalAuthProperties("s3cret"), JsonMapper.builder().build());

    private MockHttpServletResponse call(String uri, String token) throws Exception {
        var request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        if (token != null) request.addHeader(InternalAuthFilter.HEADER, token);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void internalPathsNeedTheToken() throws Exception {
        for (String uri : new String[] {"/internal/v1/refunds", "/internal", "//internal/v1/refunds", "/v1/../internal/v1/x",
                "/./internal/v1/x", "/internal//v1/x", "/%69nternal/v1/refunds", "/%69%6E%74%65%72%6E%61%6C/v1/x", "/internal;x/v1/refunds",
                "/internal;a=b;c/v1/x", "/;x/internal/v1/x", "/%2Finternal/v1/x", "/v1/%2e%2e/internal/v1/x", "/%zz/v1/x"}) {
            var denied = call(uri, null);
            assertThat(denied.getStatus()).as(uri).isEqualTo(401);
            assertThat(denied.getContentAsString()).contains("INTERNAL_TOKEN_REQUIRED");
            assertThat(call(uri, "wrong").getStatus()).as(uri + " with a wrong token").isEqualTo(401);
            assertThat(call(uri, "s3cret").getStatus()).as(uri + " with the token").isEqualTo(200);
        }
    }

    @Test
    void otherPathsAreNotTouched() throws Exception {
        for (String uri : new String[] {"/v1/campaigns", "/actuator/health", "/internalx/y", "/v1/internal/x"}) {
            assertThat(call(uri, null).getStatus()).as(uri).isEqualTo(200);
        }
    }

    @Test
    void aServiceDoesNotStartWithoutTheToken() {
        assertThatThrownBy(() -> new InternalAuthProperties(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new InternalAuthProperties(" ")).isInstanceOf(IllegalStateException.class);
    }
}
