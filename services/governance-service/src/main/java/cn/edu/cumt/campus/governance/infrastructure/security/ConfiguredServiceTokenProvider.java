package cn.edu.cumt.campus.governance.infrastructure.security;

import cn.edu.cumt.campus.governance.domain.port.ServiceTokenProvider;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class ConfiguredServiceTokenProvider implements ServiceTokenProvider {

    private final GovernanceProperties properties;

    public ConfiguredServiceTokenProvider(GovernanceProperties properties) {
        this.properties = properties;
    }

    @Override
    public Optional<String> token() {
        String token = properties.getServiceToken();
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(token);
    }
}
