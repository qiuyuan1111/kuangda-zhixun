package cn.edu.cumt.campus.resource.infrastructure.security;

import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一认证中心 JWKS（RS256）JWT 验签器。
 * 对齐 contracts/auth/auth-api.yaml（GET /api/v1/auth/jwks）：
 * - 强校验 exp（必填且未过期）、nbf、iat、iss（启用 JWKS 时必填）；
 * - 严格按 kid 匹配签名公钥（use=sig、alg=RS256），绝不回退任意首键；
 * - 刷新失败具备 30s 退避负缓存，防止认证服务异常时阻塞业务线程；
 * - 日志仅记录异常类型与固定原因，绝不输出令牌或响应片段。
 */
@Component
public class JwtJwksVerifier {

    private static final Logger log = LoggerFactory.getLogger(JwtJwksVerifier.class);
    private static final long CLOCK_SKEW_SECONDS = 60L;
    private static final long FAILURE_BACKOFF_SECONDS = 30L;

    public record VerifiedClaims(String operatorId, String role) {
    }

    private final ResourceProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Map<String, PublicKey> keyCache = new ConcurrentHashMap<>();
    private volatile Instant cacheLoadedAt = Instant.EPOCH;
    private volatile Instant nextRefreshAllowedAt = Instant.EPOCH;

    public JwtJwksVerifier(ResourceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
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
            long nowEpoch = Instant.now().getEpochSecond();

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

            String sub = claims.path("sub").asText("");
            String role = claims.path("role").asText("");
            if (role.isBlank() && claims.has("roles") && claims.get("roles").isArray() && !claims.get("roles").isEmpty()) {
                role = claims.get("roles").get(0).asText("");
            }
            if (sub.isBlank() || role.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new VerifiedClaims(sub, role));
        } catch (Exception ex) {
            log.debug("JWT JWKS verification rejected errorType={}", ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private PublicKey resolveKeyStrict(String kid) {
        long ttl = Math.max(10L, properties.getAuth().getJwksCacheSeconds());
        Instant now = Instant.now();
        boolean expired = now.isAfter(cacheLoadedAt.plusSeconds(ttl));
        if ((expired || !keyCache.containsKey(kid)) && !now.isBefore(nextRefreshAllowedAt)) {
            refreshJwks();
        }
        return keyCache.get(kid);
    }

    private synchronized void refreshJwks() {
        Instant now = Instant.now();
        if (now.isBefore(nextRefreshAllowedAt)) {
            return;
        }
        try {
            String jwksUri = properties.getAuth().getJwksUri().trim();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(jwksUri))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                nextRefreshAllowedAt = Instant.now().plusSeconds(FAILURE_BACKOFF_SECONDS);
                log.warn("JWKS fetch non-200 status={}", resp.statusCode());
                return;
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode keys = root.path("keys");
            if (!keys.isArray()) {
                nextRefreshAllowedAt = Instant.now().plusSeconds(FAILURE_BACKOFF_SECONDS);
                return;
            }
            Map<String, PublicKey> loaded = new ConcurrentHashMap<>();
            KeyFactory kf = KeyFactory.getInstance("RSA");
            for (JsonNode k : keys) {
                if (!"RSA".equals(k.path("kty").asText(""))) {
                    continue;
                }
                String use = k.path("use").asText("sig");
                String alg = k.path("alg").asText("RS256");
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
                keyCache.clear();
                keyCache.putAll(loaded);
                cacheLoadedAt = Instant.now();
                nextRefreshAllowedAt = cacheLoadedAt.plusSeconds(5L);
            } else {
                nextRefreshAllowedAt = Instant.now().plusSeconds(FAILURE_BACKOFF_SECONDS);
            }
        } catch (Exception ex) {
            nextRefreshAllowedAt = Instant.now().plusSeconds(FAILURE_BACKOFF_SECONDS);
            log.warn("JWKS refresh failed errorType={}", ex.getClass().getSimpleName());
        }
    }
}
