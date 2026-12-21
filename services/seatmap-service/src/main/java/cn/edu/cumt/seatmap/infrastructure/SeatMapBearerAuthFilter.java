package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.SeatMapAuthProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

public final class SeatMapBearerAuthFilter extends OncePerRequestFilter {
    private static final String BEARER_PREFIX = "Bearer ";

    private final SeatMapAuthProperties properties;

    public SeatMapBearerAuthFilter(SeatMapAuthProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (request.getUserPrincipal() != null) {
            filterChain.doFilter(request, response);
            return;
        }
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }
        String token = header.substring(BEARER_PREFIX.length());
        if (token.isBlank() || token.chars().anyMatch(Character::isWhitespace)) {
            filterChain.doFilter(request, response);
            return;
        }
        Optional<SeatMapPrincipal> principal = authenticate(token);
        if (principal.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }
        HttpServletRequest wrapped = new HttpServletRequestWrapper(request) {
            @Override
            public Principal getUserPrincipal() {
                return principal.get();
            }
        };
        filterChain.doFilter(wrapped, response);
    }

    private Optional<SeatMapPrincipal> authenticate(String token) {
        byte[] provided = token.getBytes(StandardCharsets.UTF_8);
        for (var entry : properties.getTokens().entrySet()) {
            String configuredToken = entry.getKey();
            SeatMapAuthProperties.TokenIdentity identity = entry.getValue();
            if (configuredToken == null || configuredToken.isBlank() || identity == null) {
                continue;
            }
            if (MessageDigest.isEqual(configuredToken.getBytes(StandardCharsets.UTF_8), provided)) {
                String operatorId = identity.getOperatorId();
                String role = identity.getRole();
                if (operatorId == null || operatorId.isBlank() || role == null || role.isBlank()) {
                    return Optional.empty();
                }
                Set<String> allowedRooms = identity.getAllowedRooms() == null ? Set.of()
                        : identity.getAllowedRooms().stream()
                        .filter(room -> room != null && !room.isBlank())
                        .map(String::trim)
                        .collect(Collectors.toUnmodifiableSet());
                return Optional.of(new SeatMapPrincipal(operatorId, role, identity.getSessionId(), allowedRooms));
            }
        }
        return Optional.empty();
    }
}
