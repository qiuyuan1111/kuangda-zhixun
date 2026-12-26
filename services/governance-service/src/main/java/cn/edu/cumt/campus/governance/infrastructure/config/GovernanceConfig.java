package cn.edu.cumt.campus.governance.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.SecureRandom;
import java.time.Clock;

/**
 * 时钟与安全随机数基础设施 Bean 配置。
 */
@Configuration
public class GovernanceConfig {

    /**
     * 提供统一 UTC 时钟 Bean。
     *
     * @return 处理结果或查询结果
     */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * 提供安全随机数生成器 Bean。
     *
     * @return 处理结果或查询结果
     */
    @Bean
    public SecureRandom secureRandom() {
        return new SecureRandom();
    }
}
