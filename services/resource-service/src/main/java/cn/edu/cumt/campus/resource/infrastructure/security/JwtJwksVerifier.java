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
 * 通过 campus.resource.auth.jwks-uri 配置（如 http://auth:8086/.well-known/jwks.json），
 * 支持公钥 TTL 缓存与未知 kid 自动刷新，零外部密钥硬编码。
 */
@Component
public class JwtJwksVerifier {

    private static final Logger log = LoggerFactory.getLogger(JwtJwksVerifier.class);

    public record VerifiedClaims(String operatorId, String role) {
    }

    private final ResourceProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Map<String, PublicKey> keyCache = new ConcurrentHashMap<>();
    private volatile Instant cacheLoadedAt = Instant.EPOCH;

    public JwtJwksVerifier(ResourceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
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
        String[] parts = jwt.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
            String alg = header.path("alg").asText("");
            if (!"RS256".equals(alg)) {
                return Optional.empty();
            }
            String kid = header.path("kid").asText("");
            PublicKey pubKey = resolveKey(kid);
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
            if (claims.has("exp") && claims.path("exp").asLong(0) <= nowEpoch) {
                return Optional.empty();
            }
            String expectedIssuer = properties.getAuth().getIssuer();
            if (expectedIssuer != null && !expectedIssuer.isBlank()) {
                if (!expectedIssuer.equals(claims.path("iss").asText(""))) {
                    return Optional.empty();
                }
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
            log.debug("JWT JWKS verification failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private PublicKey resolveKey(String kid) {
        long ttl = Math.max(10L, properties.getAuth().getJwksCacheSeconds());
        boolean expired = Instant.now().isAfter(cacheLoadedAt.plusSeconds(ttl));
        if (expired || keyCache.isEmpty() || (!kid.isBlank() && !keyCache.containsKey(kid))) {
            refreshJwks();
        }
        if (!kid.isBlank() && keyCache.containsKey(kid)) {
            return keyCache.get(kid);
        }
        return keyCache.values().stream().findFirst().orElse(null);
    }

    private synchronized void refreshJwks() {
        try {
            String jwksUri = properties.getAuth().getJwksUri().trim();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(jwksUri))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("Failed to fetch JWKS from {} status={}", jwksUri, resp.statusCode());
                return;
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode keys = root.path("keys");
            if (!keys.isArray()) {
                return;
            }
            Map<String, PublicKey> loaded = new ConcurrentHashMap<>();
            KeyFactory kf = KeyFactory.getInstance("RSA");
            int idx = 0;
            for (JsonNode k : keys) {
                if (!"RSA".equals(k.path("kty").asText(""))) {
                    continue;
                }
                String nB64 = k.path("n").asText("");
                String eB64 = k.path("e").asText("");
                if (nB64.isBlank() || eB64.isBlank()) {
                    continue;
                }
                BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(nB64));
                BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(eB64));
                PublicKey pub = kf.generatePublic(new RSAPublicKeySpec(modulus, exponent));
                String kid = k.path("kid").asText("default-" + idx++);
                loaded.put(kid, pub);
            }
            if (!loaded.isEmpty()) {
                keyCache.clear();
                keyCache.putAll(loaded);
                cacheLoadedAt = Instant.now();
            }
        } catch (Exception ex) {
            log.warn("Error refreshing JWKS: {}", ex.getMessage());
        }
    }
}
