package cn.edu.cumt.campus.search.domain.port;

/**
 * 登录会话令牌端口：签发随机令牌并对持久化令牌做不可逆摘要。
 */
public interface SessionTokenPort {

    String issue();

    String digest(String token);
}