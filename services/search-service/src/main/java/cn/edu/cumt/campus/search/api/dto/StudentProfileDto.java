package cn.edu.cumt.campus.search.api.dto;

import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;

import java.time.Instant;

/**
 * 学生账号资料 DTO（不包含密码哈希、会话令牌）。
 */
public record StudentProfileDto(
        String id,
        String studentNo,
        String name,
        String avatar,
        Instant createdAt
) {
    public static StudentProfileDto from(StudentAccount account) {
        return new StudentProfileDto(account.id(), account.studentNo(), account.name(), account.avatar(), account.createdAt());
    }
}