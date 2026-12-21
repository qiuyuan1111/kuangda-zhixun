package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.FeedbackContextService.Claims;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Signer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** 与 E 模块共用的反馈上下文 AEAD：AES-256-GCM，12 字节随机 nonce，AAD 固定。 */
public final class AesGcmFeedbackContextSigner implements Signer {
    private static final String AAD_TEXT = "campus-feedback-ctx/v1";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MAX_CONTEXT_LENGTH = 4096;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AesGcmFeedbackContextSigner(String base64Key) {
        this.key = new SecretKeySpec(decodeKey(base64Key), "AES");
    }

    @Override
    public String sign(Claims claims) {
        if (claims == null) {
            throw new IllegalArgumentException("反馈上下文载荷缺失");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jti", claims.jti());
        payload.put("userId", claims.userId());
        payload.put("roomId", claims.roomId());
        payload.put("posId", claims.posId());
        payload.put("layoutVersion", claims.layoutVersion());
        payload.put("observedAt", claims.observedAt() == null ? null : claims.observedAt().toString());
        payload.put("source", claims.source());
        payload.put("date", claims.date().toString());
        payload.put("slot", claims.slot());
        payload.put("aud", "E");
        payload.put("exp", claims.expiresAt().getEpochSecond());
        payload.put("iat", claims.issuedAt().getEpochSecond());
        byte[] plaintext;
        try {
            plaintext = JSON.writeValueAsBytes(payload);
        } catch (JsonProcessingException unavailable) {
            throw new IllegalStateException("反馈上下文载荷编码失败");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] sealed;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(AAD_TEXT.getBytes(StandardCharsets.UTF_8));
            sealed = cipher.doFinal(plaintext);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("反馈上下文签发失败");
        }
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String ctx = "v1." + encoder.encodeToString(nonce) + "." + encoder.encodeToString(sealed);
        if (ctx.length() > MAX_CONTEXT_LENGTH) {
            throw new IllegalStateException("反馈上下文长度无效");
        }
        return ctx;
    }

    private static byte[] decodeKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("seatmap.feedback-context-key is required");
        }
        String encoded = raw.trim();
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException standard) {
            try {
                decoded = Base64.getUrlDecoder().decode(encoded);
            } catch (IllegalArgumentException url) {
                throw new IllegalStateException("seatmap.feedback-context-key must be 32 bytes Base64");
            }
        }
        if (decoded.length != KEY_BYTES) {
            throw new IllegalStateException("seatmap.feedback-context-key must be 32 bytes Base64");
        }
        return decoded;
    }
}
