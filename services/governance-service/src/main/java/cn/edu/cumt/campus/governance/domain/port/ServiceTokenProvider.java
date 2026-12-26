package cn.edu.cumt.campus.governance.domain.port;

import java.util.Optional;

/**
 * 服务间调用令牌提供者端口。
 */
public interface ServiceTokenProvider {

    /**
     * 返回服务间调用令牌（未配置时为空）。
     *
     * @return 处理结果或查询结果
     */
    Optional<String> token();
}
