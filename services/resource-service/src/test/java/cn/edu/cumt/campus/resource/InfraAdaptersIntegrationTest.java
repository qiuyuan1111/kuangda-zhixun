package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import cn.edu.cumt.campus.resource.infrastructure.security.JwtJwksVerifier;
import cn.edu.cumt.campus.resource.infrastructure.storage.LocalObjectStorageAdapter;
import cn.edu.cumt.campus.resource.infrastructure.storage.S3ObsObjectStorageAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InfraAdaptersIntegrationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void testJwtJwksVerifierStrictClaimsAndKidMatching() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();

        String jwksJson = objectMapper.writeValueAsString(Map.of(
                "keys", List.of(Map.of(
                        "kty", "RSA",
                        "kid", "test-kid-1",
                        "alg", "RS256",
                        "use", "sig",
                        "n", unsignedBase64Url(pub.getModulus()),
                        "e", unsignedBase64Url(pub.getPublicExponent())
                ))
        ));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // 对齐 contracts/auth/auth-api.yaml: GET /api/v1/auth/jwks
        server.createContext("/api/v1/auth/jwks", exchange -> {
            byte[] body = jwksJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            ResourceProperties props = new ResourceProperties();
            props.getAuth().setJwksUri("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/auth/jwks");
            props.getAuth().setIssuer("campus-auth");
            props.getAuth().setAudience("resource-service");

            JwtJwksVerifier verifier = new JwtJwksVerifier(props, objectMapper);
            long now = Instant.now().getEpochSecond();

            String validJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01",
                    "role", "RESOURCE_ADMIN",
                    "iss", "campus-auth",
                    "aud", "resource-service",
                    "iat", now - 10,
                    "nbf", now - 10,
                    "exp", now + 300
            ));
            Optional<JwtJwksVerifier.VerifiedClaims> verified = verifier.verify(validJwt);
            assertThat(verified).isPresent();
            assertThat(verified.get().operatorId()).isEqualTo("admin-jwks-01");
            assertThat(verified.get().role()).isEqualTo("RESOURCE_ADMIN");
            assertThat(verified.get().roles()).containsExactly("RESOURCE_ADMIN");

            // 数组形式 aud 命中应通过
            String arrayAudJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-02",
                    "roles", List.of("STUDENT", "RESOURCE_ADMIN"),
                    "iss", "campus-auth",
                    "aud", List.of("gateway", "resource-service"),
                    "exp", now + 300
            ));
            Optional<JwtJwksVerifier.VerifiedClaims> multiRole = verifier.verify(arrayAudJwt);
            assertThat(multiRole).isPresent();
            assertThat(multiRole.get().role()).isEqualTo("RESOURCE_ADMIN");
            assertThat(multiRole.get().roles()).containsExactlyInAnyOrder("STUDENT", "RESOURCE_ADMIN");

            // 服务令牌（/api/v1/auth/service-token）：按 clientId 映射 SERVICE_E，以及 auth_role COLLECTOR 映射 COLLECTOR_SVC
            String serviceTokenJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "governance-service",
                    "clientId", "governance-service",
                    "iss", "campus-auth",
                    "aud", "resource-service",
                    "exp", now + 300
            ));
            Optional<JwtJwksVerifier.VerifiedClaims> svcClaims = verifier.verify(serviceTokenJwt);
            assertThat(svcClaims).isPresent();
            assertThat(svcClaims.get().role()).isEqualTo("SERVICE_E");
            assertThat(svcClaims.get().roles()).contains("SERVICE_E");

            String collectorAliasJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "collector-01",
                    "roles", List.of("COLLECTOR"),
                    "iss", "campus-auth",
                    "aud", "resource-service",
                    "exp", now + 300
            ));
            Optional<JwtJwksVerifier.VerifiedClaims> collectorClaims = verifier.verify(collectorAliasJwt);
            assertThat(collectorClaims).isPresent();
            assertThat(collectorClaims.get().role()).isEqualTo("COLLECTOR_SVC");
            assertThat(collectorClaims.get().roles()).contains("COLLECTOR", "COLLECTOR_SVC");

            // aud 缺失或不匹配必须拒绝（防止跨受众令牌复用）
            String missingAudJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01", "role", "RESOURCE_ADMIN", "iss", "campus-auth",
                    "exp", now + 300
            ));
            assertThat(verifier.verify(missingAudJwt)).isEmpty();

            String wrongAudJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01", "role", "RESOURCE_ADMIN", "iss", "campus-auth",
                    "aud", "monitor-service", "exp", now + 300
            ));
            assertThat(verifier.verify(wrongAudJwt)).isEmpty();

            // 缺失 exp 必须拒绝
            String noExpJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01", "role", "RESOURCE_ADMIN", "iss", "campus-auth", "aud", "resource-service"
            ));
            assertThat(verifier.verify(noExpJwt)).isEmpty();

            // 未来 nbf 必须拒绝
            String futureNbfJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01", "role", "RESOURCE_ADMIN", "iss", "campus-auth", "aud", "resource-service",
                    "nbf", now + 300, "exp", now + 600
            ));
            assertThat(verifier.verify(futureNbfJwt)).isEmpty();

            // 错误 iss 必须拒绝
            String wrongIssJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01", "role", "RESOURCE_ADMIN", "iss", "evil-issuer", "aud", "resource-service",
                    "exp", now + 300
            ));
            assertThat(verifier.verify(wrongIssJwt)).isEmpty();

            // 未知 kid 必须拒绝（绝不回退首键）
            String unknownKidJwt = signRs256(kp, "unknown-kid-999", Map.of(
                    "sub", "admin-jwks-01", "role", "RESOURCE_ADMIN", "iss", "campus-auth", "aud", "resource-service",
                    "exp", now + 300
            ));
            assertThat(verifier.verify(unknownKidJwt)).isEmpty();

            // 过期与篡改均拒绝
            String expiredJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01", "role", "RESOURCE_ADMIN", "iss", "campus-auth", "aud", "resource-service",
                    "exp", now - 60
            ));
            assertThat(verifier.verify(expiredJwt)).isEmpty();
            assertThat(verifier.verify(validJwt + "tampered")).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testS3ObsObjectStorageAdapterVerifiesExactSigV4AndDelete() throws Exception {
        String ak = "test-ak";
        String sk = "test-sk-secret";
        String region = "cn-east-3";
        Map<String, byte[]> mockBucket = new ConcurrentHashMap<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/", exchange -> {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String amzDate = exchange.getRequestHeaders().getFirst("x-amz-date");
            String payloadHash = exchange.getRequestHeaders().getFirst("x-amz-content-sha256");
            String authHeader = exchange.getRequestHeaders().getFirst("Authorization");

            String actualSha256 = LocalObjectStorageAdapter.sha256Hex(bodyBytes);
            String expectedAuth = recomputeSigV4(method, "127.0.0.1:" + port, path, amzDate, actualSha256, ak, sk, region);
            if (!actualSha256.equals(payloadHash) || !expectedAuth.equals(authHeader)) {
                exchange.sendResponseHeaders(403, -1);
                exchange.close();
                return;
            }

            if ("PUT".equals(method)) {
                mockBucket.put(path, bodyBytes);
                exchange.sendResponseHeaders(200, -1);
            } else if ("GET".equals(method)) {
                byte[] data = mockBucket.get(path);
                if (data == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    exchange.sendResponseHeaders(200, data.length);
                    exchange.getResponseBody().write(data);
                }
            } else if ("DELETE".equals(method)) {
                mockBucket.remove(path);
                exchange.sendResponseHeaders(204, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            ResourceProperties props = new ResourceProperties();
            props.getStorage().setType("obs");
            props.getStorage().setBucket("campus-resource-obs");
            props.getStorage().setEndpoint("http://127.0.0.1:" + port);
            props.getStorage().setRegion(region);
            props.getStorage().setAccessKey(ak);
            props.getStorage().setSecretKey(sk);

            S3ObsObjectStorageAdapter adapter = new S3ObsObjectStorageAdapter(props);
            byte[] payload = "excel-binary-sample".getBytes(StandardCharsets.UTF_8);
            ObjectStoragePort.StoredObject stored = adapter.putObject("notices/NTC-1/raw.xlsx", payload);
            assertThat(stored.bucket()).isEqualTo("campus-resource-obs");
            assertThat(adapter.getObject("notices/NTC-1/raw.xlsx")).isEqualTo(payload);

            // 验证 DELETE 后再次 GET 返回 404
            adapter.deleteObject("notices/NTC-1/raw.xlsx");
            assertThatThrownBy(() -> adapter.getObject("notices/NTC-1/raw.xlsx"))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getErrorCode())
                    .isEqualTo(ErrorCode.NOT_FOUND);

            // 非法字符路径（特殊符号与非 ASCII）直接 40001
            assertThatThrownBy(() -> adapter.putObject("notices/a?b=1.xlsx", payload))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BAD_REQUEST);
            assertThatThrownBy(() -> adapter.putObject("notices/中文路径.xlsx", payload))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testJwtJwksKeyRotationStaleExpiryAndRecovery() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp1 = kpg.generateKeyPair();
        KeyPair kp2 = kpg.generateKeyPair();
        RSAPublicKey pub1 = (RSAPublicKey) kp1.getPublic();
        RSAPublicKey pub2 = (RSAPublicKey) kp2.getPublic();

        String jwksKid1 = objectMapper.writeValueAsString(Map.of(
                "keys", List.of(Map.of(
                        "kty", "RSA", "kid", "kid-1", "alg", "RS256", "use", "sig",
                        "n", unsignedBase64Url(pub1.getModulus()),
                        "e", unsignedBase64Url(pub1.getPublicExponent())
                ))
        ));
        String jwksKid2 = objectMapper.writeValueAsString(Map.of(
                "keys", List.of(Map.of(
                        "kty", "RSA", "kid", "kid-2", "alg", "RS256", "use", "sig",
                        "n", unsignedBase64Url(pub2.getModulus()),
                        "e", unsignedBase64Url(pub2.getPublicExponent())
                ))
        ));

        AtomicInteger serverStatus = new AtomicInteger(200);
        AtomicReference<String> serverBody = new AtomicReference<>(jwksKid1);
        AtomicInteger fetchCount = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/auth/jwks", exchange -> {
            fetchCount.incrementAndGet();
            int st = serverStatus.get();
            if (st != 200) {
                exchange.sendResponseHeaders(st, -1);
                exchange.close();
                return;
            }
            byte[] body = serverBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            Instant t0 = Instant.parse("2026-12-16T08:00:00Z");
            MutableClock clock = new MutableClock(t0);

            ResourceProperties props = new ResourceProperties();
            props.getAuth().setJwksUri("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/auth/jwks");
            props.getAuth().setIssuer("campus-auth");
            props.getAuth().setAudience("resource-service");
            props.getAuth().setJwksCacheSeconds(60L);
            props.getAuth().setJwksMaxStaleSeconds(30L);
            props.getAuth().setJwksFailureBackoffSeconds(10L);

            JwtJwksVerifier verifier = new JwtJwksVerifier(props, objectMapper, clock);
            long expEpoch = t0.plusSeconds(600).getEpochSecond();
            String jwtKid1 = signRs256(kp1, "kid-1", Map.of(
                    "sub", "admin-jwks-rot", "role", "RESOURCE_ADMIN",
                    "iss", "campus-auth", "aud", "resource-service", "exp", expEpoch
            ));
            String jwtKid2 = signRs256(kp2, "kid-2", Map.of(
                    "sub", "admin-jwks-rot", "role", "RESOURCE_ADMIN",
                    "iss", "campus-auth", "aud", "resource-service", "exp", expEpoch
            ));

            // 1. t=0s: 首次拉取 kid-1 并验签成功
            assertThat(verifier.verify(jwtKid1)).isPresent();
            assertThat(fetchCount.get()).isEqualTo(1);

            // 2. t=65s: TTL(60s) 到期但远端返回 500；仍在 maxStale(30s, 至 90s) 宽限内，允许暂用旧键
            serverStatus.set(500);
            clock.setInstant(t0.plusSeconds(65));
            assertThat(verifier.verify(jwtKid1)).isPresent();
            assertThat(fetchCount.get()).isEqualTo(2);

            // 3. t=70s: 处于 failureBackoff(10s, 至 75s) 退避冷却内，不重复打远端，仍在宽限内
            clock.setInstant(t0.plusSeconds(70));
            assertThat(verifier.verify(jwtKid1)).isPresent();
            assertThat(fetchCount.get()).isEqualTo(2);

            // 4. t=80s: 退避结束但远端返回空 keys:[]，不得清空现有快照，仍在宽限内
            serverStatus.set(200);
            serverBody.set("{\"keys\":[]}");
            clock.setInstant(t0.plusSeconds(80));
            assertThat(verifier.verify(jwtKid1)).isPresent();
            assertThat(fetchCount.get()).isEqualTo(3);

            // 5. t=95s: 超过最长陈旧上限 (60+30=90s) 且远端持续失败，严拒已超期旧公钥 kid-1
            serverStatus.set(500);
            clock.setInstant(t0.plusSeconds(95));
            assertThat(verifier.verify(jwtKid1)).isEmpty();
            assertThat(fetchCount.get()).isEqualTo(4);

            // 6. t=110s: 退避结束且远端恢复并轮换为 kid-2，原子替换完整缓存：kid-2 通过，旧 kid-1 保持拒绝
            serverStatus.set(200);
            serverBody.set(jwksKid2);
            clock.setInstant(t0.plusSeconds(110));
            assertThat(verifier.verify(jwtKid2)).isPresent();
            assertThat(fetchCount.get()).isEqualTo(5);
            assertThat(verifier.verify(jwtKid1)).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void setInstant(Instant next) {
            this.current.set(next);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }

    private static String recomputeSigV4(String method, String host, String canonicalUri, String amzDate,
                                         String payloadSha256, String ak, String sk, String region) {
        try {
            String dateStamp = amzDate.substring(0, 8);
            String canonicalHeaders = "host:" + host + "\n"
                    + "x-amz-content-sha256:" + payloadSha256 + "\n"
                    + "x-amz-date:" + amzDate + "\n";
            String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
            String canonicalRequest = method + "\n" + canonicalUri + "\n\n" + canonicalHeaders + "\n"
                    + signedHeaders + "\n" + payloadSha256;
            String credentialScope = dateStamp + "/" + region + "/s3/aws4_request";
            String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + credentialScope + "\n"
                    + LocalObjectStorageAdapter.sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
            byte[] kDate = hmac(("AWS4" + sk).getBytes(StandardCharsets.UTF_8), dateStamp);
            byte[] kRegion = hmac(kDate, region);
            byte[] kService = hmac(kRegion, "s3");
            byte[] kSigning = hmac(kService, "aws4_request");
            String sig = HexFormat.of().formatHex(hmac(kSigning, stringToSign));
            return "AWS4-HMAC-SHA256 Credential=" + ak + "/" + credentialScope
                    + ", SignedHeaders=" + signedHeaders + ", Signature=" + sig;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(byte[] key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private String signRs256(KeyPair kp, String kid, Map<String, Object> claims) throws Exception {
        String headerB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(
                objectMapper.writeValueAsBytes(Map.of("alg", "RS256", "typ", "JWT", "kid", kid)));
        String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(
                objectMapper.writeValueAsBytes(claims));
        String signingInput = headerB64 + "." + payloadB64;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        String sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
        return signingInput + "." + sigB64;
    }

    private static String unsignedBase64Url(BigInteger val) {
        byte[] bytes = val.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] stripped = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, stripped, 0, stripped.length);
            bytes = stripped;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
