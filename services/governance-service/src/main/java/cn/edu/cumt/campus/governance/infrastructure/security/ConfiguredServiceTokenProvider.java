package cn.edu.cumt.campus.governance.infrastructure.security;

import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 读取配置服务令牌的提供者实现。
 */
@Component
public class ConfiguredServiceTokenProvider implements ServiceTokenProvider {

    private final GovernanceProperties properties;

    /**
     * 创建 {@link ConfiguredServiceTokenProvider} 实例并注入所需依赖。
     *
     * @param properties 入参 {@code properties}
     */
    public ConfiguredServiceTokenProvider(GovernanceProperties properties) {
        this.properties = properties;
    }

    /**
     * 返回服务间调用令牌（未配置时为空）。
     *
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<String> token() {
        String token = properties.getServiceToken();
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(token);
    }
}
