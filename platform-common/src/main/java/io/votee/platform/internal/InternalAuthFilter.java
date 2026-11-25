package io.votee.platform.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import tools.jackson.databind.ObjectMapper;

/**
 * Service-to-service credential for {@code /internal/**}: the request must carry {@link #HEADER} with the shared
 * secret. Public endpoints are not looked at. The path is normalized first (repeated slashes, {@code .} and
 * {@code ..}) so that {@code //internal/...} cannot slip past the prefix check.
 */
public class InternalAuthFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Votee-Internal-Token";

    private final byte[] token;
    private final ObjectMapper mapper;

    public InternalAuthFilter(InternalAuthProperties props, ObjectMapper mapper) {
        this.token = props.token().getBytes(StandardCharsets.UTF_8);
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isInternal(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = request.getHeader(HEADER);
        if (presented == null || !MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), token)) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            mapper.writeValue(response.getOutputStream(), Map.of("error",
                    Map.of("code", "INTERNAL_TOKEN_REQUIRED", "message", "this endpoint is for other Votee services")));
            return;
        }
        chain.doFilter(request, response);
    }

    static boolean isInternal(String uri) {
        String path = normalize(uri);
        return path.equals("/internal") || path.startsWith("/internal/");
    }

    private static String normalize(String uri) {
        var segments = new java.util.ArrayDeque<String>();
        for (String s : uri.split("/")) {
            if (s.isEmpty() || s.equals(".")) continue;
            if (s.equals("..")) {
                segments.pollLast();
            } else {
                segments.addLast(s);
            }
        }
        return "/" + String.join("/", segments);
    }
}
