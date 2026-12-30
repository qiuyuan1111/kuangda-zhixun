package cn.edu.cumt.campus.search.api.dto;

import cn.edu.cumt.campus.search.application.StudentAuthSession;

import java.time.Instant;

/**
 * 学生注册/登录成功响应：令牌 + 有效期 + 学生资料。
 */
public record StudentAuthDataDto(
        String token,
        Instant expiresAt,
        StudentProfileDto student
) {
    public static StudentAuthDataDto from(StudentAuthSession session) {
        return new StudentAuthDataDto(
                session.token(),
                session.expiresAt(),
                StudentProfileDto.from(session.account())
        );
    }
}