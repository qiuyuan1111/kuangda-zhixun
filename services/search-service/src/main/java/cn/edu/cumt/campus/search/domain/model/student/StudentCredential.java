package cn.edu.cumt.campus.search.domain.model.student;

/**
 * 登录校验用学生凭据（密码哈希只在服务端使用，不返回前端）。
 */
public record StudentCredential(String passwordHash, StudentAccount account) {
}