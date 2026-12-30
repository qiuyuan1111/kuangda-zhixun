package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;

import java.time.Instant;

/**
 * 学生注册/登录成功后的会话结果；token 仅在下发时出现一次。
 */
public record StudentAuthSession(String token, Instant expiresAt, StudentAccount account) {
}