package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.FeedbackContextService.Claims;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AesGcmFeedbackContextSignerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String AAD = "campus-feedback-ctx/v1";
    private static final byte[] KEY_BYTES = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final Instant ISSUED_AT = Instant.parse("2026-12-16T02:30:00Z");

    @Test
    void signsECompatibleAesGcmTokenWithRandomNonceAndExplicitClaims() throws Exception {
        var signer = new AesGcmFeedbackContextSigner(Base64.getEncoder().encodeToString(KEY_BYTES));
        Instant observedAt = Instant.parse("2026-12-16T02:29:00.123Z");
        Claims claims = claims(observedAt, "LIVE");

        String first = signer.sign(claims);
        String second = signer.sign(claims);

        assertThat(first).startsWith("v1.").hasSizeLessThanOrEqualTo(4096).isNotEqualTo(second);
        assertThat(first).doesNotContain("internal-a").doesNotContain("stu-001");
        assertDecrypted(first, claims);
        assertDecrypted(second, claims);
    }

    @Test
    void nullObservationKeepsExplicitNullFields() throws Exception {
        var signer = new AesGcmFeedbackContextSigner(
                Base64.getUrlEncoder().withoutPadding().encodeToString(KEY_BYTES));

        String token = signer.sign(claims(null, null));

        JsonNode plain = JSON.readTree(decrypt(token, KEY_BYTES));
        assertThat(plain.has("observedAt")).isTrue();
        assertThat(plain.path("observedAt").isNull()).isTrue();
        assertThat(plain.has("source")).isTrue();
        assertThat(plain.path("source").isNull()).isTrue();
    }

    @Test
    void rejectsMissingMalformedOrWrongLengthKeyWithoutLeakingValue() {
        for (String raw : new String[]{null, "", "   ", "not-base64!!",
                Base64.getEncoder().encodeToString(new byte[31]),
                Base64.getEncoder().encodeToString(new byte[33])}) {
            assertThatThrownBy(() -> new AesGcmFeedbackContextSigner(raw))
                    .isInstanceOf(IllegalStateException.class)
                    .satisfies(failure -> {
                        if (raw != null && !raw.isBlank()) {
                            assertThat(failure.getMessage()).doesNotContain(raw);
                        }
                    });
        }
        assertThat(new AesGcmFeedbackContextSigner(Base64.getEncoder().encodeToString(KEY_BYTES))).isNotNull();
        byte[] highBytes = new byte[32];
        java.util.Arrays.fill(highBytes, (byte) 0xff);
        assertThat(new AesGcmFeedbackContextSigner(
                Base64.getUrlEncoder().withoutPadding().encodeToString(highBytes))).isNotNull();
    }

    @Test
    void tamperedCiphertextOrWrongKeyIsRejected() throws Exception {
        var signer = new AesGcmFeedbackContextSigner(Base64.getEncoder().encodeToString(KEY_BYTES));
        String token = signer.sign(claims(Instant.parse("2026-12-16T02:29:00Z"), "SIMULATED"));
        String[] parts = token.split("\\.", -1);
        char first = parts[2].charAt(0);
        String tampered = parts[0] + "." + parts[1] + "." + (first == 'A' ? 'B' : 'A')
                + parts[2].substring(1);
        byte[] wrongKey = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.US_ASCII);

        assertThatThrownBy(() -> decrypt(tampered, KEY_BYTES))
                .isInstanceOf(GeneralSecurityException.class);
        assertThatThrownBy(() -> decrypt(token, wrongKey))
                .isInstanceOf(GeneralSecurityException.class);
    }

    private static Claims claims(Instant observedAt, String source) {
        return new Claims(UUID.fromString("11111111-2222-4333-8444-555555555555").toString(), "stu-001",
                "B2-B203", "internal-a", 1L, observedAt, source, LocalDate.parse("2026-12-16"), "S3",
                ISSUED_AT, ISSUED_AT.plusSeconds(600));
    }

    private static void assertDecrypted(String token, Claims claims) throws Exception {
        String[] parts = token.split("\\.", -1);
        assertThat(parts).hasSize(3);
        assertThat(parts[0]).isEqualTo("v1");
        for (int index = 1; index < parts.length; index++) {
            assertThat(parts[index]).matches("[A-Za-z0-9_-]+");
        }
        byte[] nonce = Base64.getUrlDecoder().decode(parts[1]);
        assertThat(nonce).hasSize(12);
        byte[] plaintext = decrypt(token, KEY_BYTES);
        assertThat(plaintext.length).isLessThanOrEqualTo(16384);
        JsonNode payload = JSON.readTree(plaintext);
        assertThat(payload.isObject()).isTrue();
        assertThat(payload.size()).isEqualTo(12);
        Set<String> names = new HashSet<>();
        payload.fieldNames().forEachRemaining(names::add);
        assertThat(names).containsExactlyInAnyOrder("jti", "userId", "roomId", "posId", "layoutVersion",
                "observedAt", "source", "date", "slot", "aud", "iat", "exp");
        assertThat(payload.path("jti").textValue()).isEqualTo(claims.jti());
        assertThat(payload.path("userId").textValue()).isEqualTo("stu-001");
        assertThat(payload.path("roomId").textValue()).isEqualTo("B2-B203");
        assertThat(payload.path("posId").textValue()).isEqualTo("internal-a");
        assertThat(payload.path("layoutVersion").longValue()).isEqualTo(1L);
        if (claims.observedAt() == null) {
            assertThat(payload.path("observedAt").isNull()).isTrue();
        } else {
            assertThat(payload.path("observedAt").textValue()).isEqualTo(claims.observedAt().toString());
        }
        if (claims.source() == null) {
            assertThat(payload.path("source").isNull()).isTrue();
        } else {
            assertThat(payload.path("source").textValue()).isEqualTo(claims.source());
        }
        assertThat(payload.path("date").textValue()).isEqualTo("2026-12-16");
        assertThat(payload.path("slot").textValue()).isEqualTo("S3");
        assertThat(payload.path("aud").textValue()).isEqualTo("E");
        assertThat(payload.path("iat").longValue()).isEqualTo(ISSUED_AT.getEpochSecond());
        assertThat(payload.path("exp").longValue()).isEqualTo(ISSUED_AT.plusSeconds(600).getEpochSecond());
    }

    private static byte[] decrypt(String token, byte[] key) throws Exception {
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || !"v1".equals(parts[0])) {
            throw new GeneralSecurityException("invalid token");
        }
        byte[] nonce = Base64.getUrlDecoder().decode(parts[1]);
        byte[] sealed = Base64.getUrlDecoder().decode(parts[2]);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(AAD.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(sealed);
    }
}
