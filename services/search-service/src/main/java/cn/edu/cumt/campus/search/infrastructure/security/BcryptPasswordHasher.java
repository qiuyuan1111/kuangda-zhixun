package cn.edu.cumt.campus.search.infrastructure.security;

import cn.edu.cumt.campus.search.domain.port.PasswordHasher;
import org.mindrot.jbcrypt.BCrypt;
import org.springframework.stereotype.Component;

/**
 * 学生密码哈希：BCrypt（成本 12），存储格式为 BCrypt 60 字符哈希串。
 */
@Component
public class BcryptPasswordHasher implements PasswordHasher {

    private static final int COST = 12;

    @Override
    public String hash(String rawPassword) {
        return BCrypt.hashpw(rawPassword, BCrypt.gensalt(COST));
    }

    @Override
    public boolean matches(String rawPassword, String encodedHash) {
        if (rawPassword == null || encodedHash == null || !encodedHash.startsWith("$2")) {
            return false;
        }
        try {
            return BCrypt.checkpw(rawPassword, encodedHash);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}