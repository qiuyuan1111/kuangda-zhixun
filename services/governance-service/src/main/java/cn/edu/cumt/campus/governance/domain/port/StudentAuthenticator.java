package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.StudentPrincipal;

/**
 * 请求主体认证端口。
 */
public interface StudentAuthenticator {

    /**
     * 解析并校验 Bearer 令牌，返回已认证主体。
     *
     * @param authorizationHeader Authorization 请求头（Bearer 令牌）
     * @return 处理结果或查询结果
     */
    StudentPrincipal authenticate(String authorizationHeader);
}
