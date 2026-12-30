package cn.edu.cumt.campus.search.domain.model.student;

import java.time.Instant;

/**
 * 学生账号对外可见资料（不含密码哈希）。
 */
public record StudentAccount(
        String id,
        String studentNo,
        String name,
        String avatar,
        Instant createdAt
) {
}