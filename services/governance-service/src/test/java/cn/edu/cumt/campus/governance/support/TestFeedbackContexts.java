package cn.edu.cumt.campus.governance.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 测试用反馈上下文令牌构造工具：按 D 模块格式生成 AES-256-GCM 加密令牌并支持篡改密文。
 */
public final class TestFeedbackContexts {

    private static final int KEY_LENGTH_BYTES = 32;
    private static final int NONCE_LENGTH_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String TOKEN_PREFIX = "v1";
    private static final String CIPHER_ALGORITHM = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";

    public static final byte[] KEY = filledKey();
    public static final String KEY_BASE64 = Base64.getEncoder().encodeToString(KEY);
    public static final String AAD_TEXT = "campus-feedback-ctx/v1";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    private TestFeedbackContexts() {
    }

    /**
     * 生成标准测试上下文令牌（B2-A302 / P-B2A302-V1-0101 / 布局版本 1 / S3 / LIVE）。
     *
     * @param userId 学生用户标识
     * @param iat    签发时间
     * @param exp    过期时间
     * @return v1 格式加密上下文令牌
     */
    public static String standardToken(String userId, Instant iat, Instant exp) {
        return token(userId, "B2-A302", "P-B2A302-V1-0101", 1L,
                Instant.parse("2026-12-16T09:55:00Z"), "LIVE",
                LocalDate.of(2026, 12, 16), "S3", iat, exp, "E");
    }

    /**
     * 构造指定声明字段的加密上下文令牌。
     *
     * @param userId        学生用户标识
     * @param roomId        教室标识
     * @param posId         座位内部位置标识
     * @param layoutVersion 布局版本号
     * @param observedAt    观测时间（可空）
     * @param source        观测来源（可空）
     * @param date          自习日期
     * @param slot          教学时段编码
     * @param iat           签发时间
     * @param exp           过期时间
     * @param aud           令牌受众
     * @return v1 格式加密上下文令牌
     */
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

    /**
     * 使用测试密钥将声明映射加密为 v1 上下文令牌。
     *
     * @param claims 上下文声明
     * @return v1 格式加密上下文令牌
     */
    public static String encryptClaims(Map<String, Object> claims) {
        try {
            byte[] plaintext = MAPPER.writeValueAsBytes(claims);
            byte[] nonce = new byte[NONCE_LENGTH_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, KEY_ALGORITHM),
                    new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(AAD_TEXT.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(plaintext);
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return TOKEN_PREFIX + "." + encoder.encodeToString(nonce) + "." + encoder.encodeToString(ciphertext);
        } catch (JsonProcessingException | GeneralSecurityException e) {
            throw new IllegalStateException("test context encryption failed", e);
        }
    }

    /**
     * 篡改令牌密文首字符以构造非法签名测试样本。
     *
     * @param token 原始上下文令牌
     * @return 密文被篡改的令牌
     */
    public static String tamperCiphertext(String token) {
        String[] parts = token.split("\\.", -1);
        char first = parts[2].charAt(0);
        char replacement = first == 'A' ? 'B' : 'A';
        parts[2] = replacement + parts[2].substring(1);
        return String.join(".", parts);
    }

    private static byte[] filledKey() {
        byte[] key = new byte[KEY_LENGTH_BYTES];
        Arrays.fill(key, (byte) 1);
        return key;
    }
}
