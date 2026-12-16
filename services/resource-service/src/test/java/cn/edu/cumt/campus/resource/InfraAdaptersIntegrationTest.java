package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import cn.edu.cumt.campus.resource.infrastructure.security.JwtJwksVerifier;
import cn.edu.cumt.campus.resource.infrastructure.storage.S3ObsObjectStorageAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InfraAdaptersIntegrationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void testJwtJwksVerifierWithRealRsaKeypairAndJwksEndpoint() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();

        String jwksJson = objectMapper.writeValueAsString(Map.of(
                "keys", java.util.List.of(Map.of(
                        "kty", "RSA",
                        "kid", "test-kid-1",
                        "alg", "RS256",
                        "use", "sig",
                        "n", unsignedBase64Url(pub.getModulus()),
                        "e", unsignedBase64Url(pub.getPublicExponent())
                ))
        ));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/.well-known/jwks.json", exchange -> {
            byte[] body = jwksJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            ResourceProperties props = new ResourceProperties();
            props.getAuth().setJwksUri("http://127.0.0.1:" + server.getAddress().getPort() + "/.well-known/jwks.json");
            props.getAuth().setIssuer("campus-auth");

            JwtJwksVerifier verifier = new JwtJwksVerifier(props, objectMapper);
            String validJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01",
                    "role", "RESOURCE_ADMIN",
                    "iss", "campus-auth",
                    "exp", Instant.now().plusSeconds(300).getEpochSecond()
            ));

            Optional<JwtJwksVerifier.VerifiedClaims> verified = verifier.verify(validJwt);
            assertThat(verified).isPresent();
            assertThat(verified.get().operatorId()).isEqualTo("admin-jwks-01");
            assertThat(verified.get().role()).isEqualTo("RESOURCE_ADMIN");

            // 过期令牌必须被拒绝
            String expiredJwt = signRs256(kp, "test-kid-1", Map.of(
                    "sub", "admin-jwks-01",
                    "role", "RESOURCE_ADMIN",
                    "iss", "campus-auth",
                    "exp", Instant.now().minusSeconds(60).getEpochSecond()
            ));
            assertThat(verifier.verify(expiredJwt)).isEmpty();

            // 篡改签名必须被拒绝
            assertThat(verifier.verify(validJwt + "tampered")).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testS3ObsObjectStorageAdapterPutGetAndNotFound() throws Exception {
        Map<String, byte[]> mockBucket = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !auth.startsWith("AWS4-HMAC-SHA256 ")) {
                exchange.sendResponseHeaders(403, -1);
                exchange.close();
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if ("PUT".equals(exchange.getRequestMethod())) {
                byte[] data = exchange.getRequestBody().readAllBytes();
                mockBucket.put(path, data);
                exchange.sendResponseHeaders(200, -1);
            } else if ("GET".equals(exchange.getRequestMethod())) {
                byte[] data = mockBucket.get(path);
                if (data == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    exchange.sendResponseHeaders(200, data.length);
                    exchange.getResponseBody().write(data);
                }
            }
            exchange.close();
        });
        server.start();
        try {
            ResourceProperties props = new ResourceProperties();
            props.getStorage().setType("obs");
            props.getStorage().setBucket("campus-resource-obs");
            props.getStorage().setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
            props.getStorage().setRegion("cn-east-3");
            props.getStorage().setAccessKey("test-ak");
            props.getStorage().setSecretKey("test-sk");

            S3ObsObjectStorageAdapter adapter = new S3ObsObjectStorageAdapter(props);
            byte[] payload = "excel-binary-sample".getBytes(StandardCharsets.UTF_8);
            ObjectStoragePort.StoredObject stored = adapter.putObject("notices/NTC-1/raw.xlsx", payload);
            assertThat(stored.bucket()).isEqualTo("campus-resource-obs");
            assertThat(stored.sizeBytes()).isEqualTo(payload.length);

            byte[] downloaded = adapter.getObject("notices/NTC-1/raw.xlsx");
            assertThat(downloaded).isEqualTo(payload);

            assertThatThrownBy(() -> adapter.getObject("notices/NTC-1/missing.xlsx"))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getErrorCode())
                    .isEqualTo(ErrorCode.NOT_FOUND);
        } finally {
            server.stop(0);
        }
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
