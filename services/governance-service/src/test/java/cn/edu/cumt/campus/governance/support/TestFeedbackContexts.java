package cn.edu.cumt.campus.governance.support;

import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class TestFeedbackContexts {

    public static final byte[] KEY = filledKey();
    public static final String KEY_BASE64 = Base64.getEncoder().encodeToString(KEY);
    public static final String AAD_TEXT = "campus-feedback-ctx/v1";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    private TestFeedbackContexts() {
    }

    public static String standardToken(String userId, Instant iat, Instant exp) {
        return token(userId, "B2-A302", "P-B2A302-V1-0101", 1L,
                Instant.parse("2026-12-16T09:55:00Z"), "LIVE",
                LocalDate.of(2026, 12, 16), "S3", iat, exp, "E");
    }

    public static String token(
            String userId,
            String roomId,
            String posId,
            long layoutVersion,
            Instant observedAt,
            String source,
            LocalDate date,
            String slot,
            Instant iat,
            Instant exp,
            String aud
    ) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("jti", UUID.randomUUID().toString());
        claims.put("userId", userId);
        claims.put("roomId", roomId);
        claims.put("posId", posId);
        claims.put("layoutVersion", layoutVersion);
        claims.put("observedAt", observedAt == null ? null : observedAt.toString());
        claims.put("source", source);
        claims.put("date", date == null ? null : date.toString());
        claims.put("slot", slot);
        claims.put("aud", aud);
        claims.put("exp", exp.getEpochSecond());
        claims.put("iat", iat.getEpochSecond());
        return encryptClaims(claims);
    }

    public static String encryptClaims(Map<String, Object> claims) {
        try {
            byte[] plaintext = MAPPER.writeValueAsBytes(claims);
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(AAD_TEXT.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(plaintext);
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return "v1." + encoder.encodeToString(nonce) + "." + encoder.encodeToString(ciphertext);
        } catch (Exception e) {
            throw new IllegalStateException("test context encryption failed", e);
        }
    }

    public static String tamperCiphertext(String token) {
        String[] parts = token.split("\\.", -1);
        char last = parts[2].charAt(parts[2].length() - 1);
        char replacement = last == 'A' ? 'B' : 'A';
        parts[2] = parts[2].substring(0, parts[2].length() - 1) + replacement;
        return String.join(".", parts);
    }

    private static byte[] filledKey() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 1);
        return key;
    }
}
