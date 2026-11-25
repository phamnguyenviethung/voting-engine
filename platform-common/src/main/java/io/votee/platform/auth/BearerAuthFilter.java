package io.votee.platform.auth;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import tools.jackson.databind.ObjectMapper;

/**
 * Requires a valid Bearer token on every request that is not listed in {@code public-paths}, and
 * optionally a role and a minimum identity level. The verified {@link Caller} is exposed as a
 * request attribute (see {@link CallerArgumentResolver}). Failures use the shared error format.
 */
public class BearerAuthFilter extends OncePerRequestFilter {
    static final String ATTRIBUTE = "votee.caller";

    private final JwtVerifier verifier;
    private final AuthProperties props;
    private final ObjectMapper mapper;
    private final AntPathMatcher matcher = new AntPathMatcher();

    public BearerAuthFilter(JwtVerifier verifier, AuthProperties props, ObjectMapper mapper) {
        this.verifier = verifier;
        this.props = props;
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return props.publicPaths().stream().anyMatch(p -> matcher.match(p, path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            reject(response, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "a Bearer access token is required");
            return;
        }
        Caller caller;
        try {
            caller = verifier.verify(header.substring(7).trim());
        } catch (AuthException e) {
            reject(response, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", e.getMessage());
            return;
        }
        boolean readsWithReadRole = ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))
                && props.readRoles().stream().anyMatch(caller.roles()::contains);
        if (props.requiredRole() != null && !caller.roles().contains(props.requiredRole()) && !readsWithReadRole) {
            reject(response, HttpStatus.FORBIDDEN, props.requiredRole() + "_REQUIRED", "the " + props.requiredRole() + " role is required");
            return;
        }
        if (props.minIdentity() != null && !caller.level().atLeast(props.minIdentity())) {
            String code = props.minIdentity() == IdentityLevel.VERIFIED_ACCOUNT ? "VERIFICATION_REQUIRED" : "ACCOUNT_REQUIRED";
            reject(response, HttpStatus.FORBIDDEN, code, "a " + props.minIdentity() + " identity is required");
            return;
        }
        request.setAttribute(ATTRIBUTE, caller);
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, HttpStatus status, String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), java.util.Map.of("error", java.util.Map.of("code", code, "message", message)));
    }
}
