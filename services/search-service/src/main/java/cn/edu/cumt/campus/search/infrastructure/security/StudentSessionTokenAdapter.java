package cn.edu.cumt.campus.search.infrastructure.security;

import cn.edu.cumt.campus.search.domain.port.SessionTokenPort;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 学生登录会话令牌：随机 256 位令牌只返回给客户端，服务端仅保存 SHA-256 摘要。
 */
@Component
public class StudentSessionTokenAdapter implements SessionTokenPort {

    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public String issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Override
    public String digest(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("会话令牌摘要算法不可用", ex);
        }
    }
}