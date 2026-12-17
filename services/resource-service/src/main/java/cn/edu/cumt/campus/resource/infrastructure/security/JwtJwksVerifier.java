package cn.edu.cumt.campus.resource.infrastructure.security;

import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 统一认证中心 JWKS（RS256）JWT 验签器。
 * 对齐 contracts/auth/auth-api.yaml（GET /api/v1/auth/jwks 与 POST /api/v1/auth/service-token）：
 * - 强校验 exp（必填且未过期）、nbf、iat、iss（必填）、aud（必填，支持字符串或数组）；
 * - 支持多角色声明（role / roles 数组）及服务令牌 clientId/sub 角色映射，不因仅取 roles[0] 导致错判；
 * - 严格按 kid 匹配签名公钥（use=sig、alg=RS256），绝不回退任意首键；
 * - 成功刷新时原子替换完整不可变密钥快照；刷新失败按独立退避时间限流，且超过 TTL + jwksMaxStaleSeconds 后严拒旧键；
 * - 日志仅记录异常类型与固定原因，绝不输出令牌或响应片段。
 */
@Component
public class JwtJwksVerifier {

    private static final Logger log = LoggerFactory.getLogger(JwtJwksVerifier.class);
    private static final long CLOCK_SKEW_SECONDS = 60L;

    public record VerifiedClaims(String operatorId, String role, Set<String> roles) {
    }

    private record JwksSnapshot(Map<String, PublicKey> keys, Instant loadedAt) {
        private static final JwksSnapshot EMPTY = new JwksSnapshot(Map.of(), Instant.EPOCH);
    }

    private final ResourceProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Clock clock;
    private volatile JwksSnapshot cacheSnapshot = JwksSnapshot.EMPTY;
    private volatile Instant nextRefreshAllowedAt = Instant.EPOCH;

    @Autowired
    public JwtJwksVerifier(ResourceProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, Clock.systemUTC());
    }

    public JwtJwksVerifier(ResourceProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    public boolean isEnabled() {
        String uri = properties.getAuth().getJwksUri();
        return uri != null && !uri.isBlank();
    }

    public Optional<VerifiedClaims> verify(String jwt) {
        if (!isEnabled() || jwt == null) {
            return Optional.empty();
        }
        String expectedIssuer = properties.getAuth().getIssuer();
        if (expectedIssuer == null || expectedIssuer.isBlank()) {
            log.warn("JWKS enabled but AUTH_ISSUER is blank; failing closed");
            return Optional.empty();
        }
        Set<String> expectedAudiences = parseExpectedAudiences(properties.getAuth().getAudience());
        if (expectedAudiences.isEmpty()) {
            log.warn("JWKS enabled but AUTH_AUDIENCE is blank; failing closed");
            return Optional.empty();
        }
        String[] parts = jwt.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
            if (!"RS256".equals(header.path("alg").asText(""))) {
                return Optional.empty();
            }
            String kid = header.path("kid").asText("");
            if (kid.isBlank()) {
                return Optional.empty();
            }
            PublicKey pubKey = resolveKeyStrict(kid);
            if (pubKey == null) {
                return Optional.empty();
            }

            byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            byte[] signatureBytes = Base64.getUrlDecoder().decode(parts[2]);
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(pubKey);
            verifier.update(signingInput);
            if (!verifier.verify(signatureBytes)) {
                return Optional.empty();
            }

            JsonNode claims = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
            long nowEpoch = clock.instant().getEpochSecond();

            // 1. exp 必填且未过期
            if (!claims.hasNonNull("exp") || !claims.get("exp").isIntegralNumber()
                    || claims.get("exp").asLong() <= nowEpoch) {
                return Optional.empty();
            }
            // 2. nbf（若存在则不得晚于当前时间+时钟容差）
            if (claims.hasNonNull("nbf") && claims.get("nbf").asLong() > nowEpoch + CLOCK_SKEW_SECONDS) {
                return Optional.empty();
            }
            // 3. iat（若存在则不得明显晚于当前时间）
            if (claims.hasNonNull("iat") && claims.get("iat").asLong() > nowEpoch + CLOCK_SKEW_SECONDS) {
                return Optional.empty();
            }
            // 4. iss 必填且精确匹配
            if (!expectedIssuer.equals(claims.path("iss").asText(""))) {
                return Optional.empty();
            }
            // 5. aud 必填且至少一项命中 AUTH_AUDIENCE（支持字符串或字符串数组，对齐 /api/v1/auth/service-token）
            if (!matchesAudience(claims.get("aud"), expectedAudiences)) {
                return Optional.empty();
            }

            String sub = claims.path("sub").asText("").trim();
            if (sub.isBlank()) {
                return Optional.empty();
            }

            Set<String> resolvedRoles = extractRoles(claims, sub);
            if (resolvedRoles.isEmpty()) {
                return Optional.empty();
            }
            String primaryRole = selectPrimaryRole(resolvedRoles);
            return Optional.of(new VerifiedClaims(sub, primaryRole, Collections.unmodifiableSet(resolvedRoles)));
        } catch (Exception ex) {
            log.debug("JWT JWKS verification rejected errorType={}", ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static String selectPrimaryRole(Set<String> resolvedRoles) {
        for (String preferred : java.util.List.of(
                "RESOURCE_ADMIN", "COLLECTOR_SVC", "SERVICE_E", "SERVICE_D", "SERVICE_C", "SERVICE_B")) {
            if (resolvedRoles.contains(preferred)) {
                return preferred;
            }
        }
        return resolvedRoles.iterator().next();
    }

    private static Set<String> parseExpectedAudiences(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .collect(Collectors.toSet());
    }

    private static boolean matchesAudience(JsonNode audNode, Set<String> expectedAudiences) {
        if (audNode == null || audNode.isNull()) {
            return false;
        }
        if (audNode.isTextual()) {
            return expectedAudiences.contains(audNode.asText("").trim());
        }
        if (audNode.isArray()) {
            for (JsonNode item : audNode) {
                if (item.isTextual() && expectedAudiences.contains(item.asText("").trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private Set<String> extractRoles(JsonNode claims, String sub) {
        Set<String> roles = new LinkedHashSet<>();
        Map<String, String> aliases = properties.getAuth().getRoleAliases();
        Map<String, String> serviceClientRoles = properties.getAuth().getServiceClientRoles();

        addNormalizedRole(roles, claims.path("role").asText(""), aliases);
        JsonNode rolesNode = claims.get("roles");
        if (rolesNode != null && rolesNode.isArray()) {
            for (JsonNode item : rolesNode) {
                if (item.isTextual()) {
                    addNormalizedRole(roles, item.asText(""), aliases);
                }
            }
        }
        // 服务令牌（/api/v1/auth/service-token）按 clientId / client_id / sub 映射服务角色（SERVICE_B~E / COLLECTOR_SVC）
        if (serviceClientRoles != null && !serviceClientRoles.isEmpty()) {
            String clientId = claims.path("clientId").asText("");
            if (clientId.isBlank()) {
                clientId = claims.path("client_id").asText("");
            }
            if (!clientId.isBlank() && serviceClientRoles.containsKey(clientId.trim())) {
                addNormalizedRole(roles, serviceClientRoles.get(clientId.trim()), aliases);
            }
            if (serviceClientRoles.containsKey(sub)) {
                addNormalizedRole(roles, serviceClientRoles.get(sub), aliases);
            }
        }
        return roles;
    }

    private static void addNormalizedRole(Set<String> roles, String rawRole, Map<String, String> aliases) {
        if (rawRole == null || rawRole.isBlank()) {
            return;
        }
        String trimmed = rawRole.trim();
        roles.add(trimmed);
        if (aliases != null && aliases.containsKey(trimmed)) {
            String mapped = aliases.get(trimmed);
            if (mapped != null && !mapped.isBlank()) {
                roles.add(mapped.trim());
            }
        }
    }

    private PublicKey resolveKeyStrict(String kid) {
        long ttlSeconds = Math.max(10L, properties.getAuth().getJwksCacheSeconds());
        long maxStaleSeconds = Math.max(0L, properties.getAuth().getJwksMaxStaleSeconds());
        Instant now = clock.instant();
        JwksSnapshot snapshot = cacheSnapshot;
        boolean loaded = snapshot.loadedAt().isAfter(Instant.EPOCH);
        boolean expired = !loaded || now.isAfter(snapshot.loadedAt().plusSeconds(ttlSeconds));
        boolean missingKid = !snapshot.keys().containsKey(kid);
        if ((expired || missingKid) && !now.isBefore(nextRefreshAllowedAt)) {
            refreshJwks();
            snapshot = cacheSnapshot;
            loaded = snapshot.loadedAt().isAfter(Instant.EPOCH);
        }
        if (!loaded) {
            return null;
        }
        Instant hardExpireAt = snapshot.loadedAt().plusSeconds(ttlSeconds + maxStaleSeconds);
        if (clock.instant().isAfter(hardExpireAt)) {
            log.warn("JWKS cache exceeded max stale window loadedAt={} hardExpireAt={}",
                    snapshot.loadedAt(), hardExpireAt);
            return null;
        }
        return snapshot.keys().get(kid);
    }

    private synchronized void refreshJwks() {
        Instant now = clock.instant();
        if (now.isBefore(nextRefreshAllowedAt)) {
            return;
        }
        long failureBackoffSeconds = Math.max(1L, properties.getAuth().getJwksFailureBackoffSeconds());
        try {
            String jwksUri = properties.getAuth().getJwksUri().trim();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(jwksUri))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                nextRefreshAllowedAt = clock.instant().plusSeconds(failureBackoffSeconds);
                log.warn("JWKS fetch non-200 status={}", resp.statusCode());
                return;
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode keys = root.path("keys");
            if (!keys.isArray()) {
                nextRefreshAllowedAt = clock.instant().plusSeconds(failureBackoffSeconds);
                return;
            }
            Map<String, PublicKey> loaded = new HashMap<>();
            KeyFactory kf = KeyFactory.getInstance("RSA");
            for (JsonNode k : keys) {
                if (!"RSA".equals(k.path("kty").asText(""))) {
                    continue;
                }
                String use = k.path("use").asText("");
                String alg = k.path("alg").asText("");
                if (!"sig".equals(use) || !"RS256".equals(alg)) {
                    continue;
                }
                String kid = k.path("kid").asText("");
                String nB64 = k.path("n").asText("");
                String eB64 = k.path("e").asText("");
                if (kid.isBlank() || nB64.isBlank() || eB64.isBlank()) {
                    continue;
                }
                BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(nB64));
                BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(eB64));
                PublicKey pub = kf.generatePublic(new RSAPublicKeySpec(modulus, exponent));
                loaded.put(kid, pub);
            }
            if (!loaded.isEmpty()) {
                Instant refreshedAt = clock.instant();
                cacheSnapshot = new JwksSnapshot(Map.copyOf(loaded), refreshedAt);
                nextRefreshAllowedAt = refreshedAt.plusSeconds(5L);
            } else {
                nextRefreshAllowedAt = clock.instant().plusSeconds(failureBackoffSeconds);
            }
        } catch (Exception ex) {
            nextRefreshAllowedAt = clock.instant().plusSeconds(failureBackoffSeconds);
            log.warn("JWKS refresh failed errorType={}", ex.getClass().getSimpleName());
        }
    }
}
