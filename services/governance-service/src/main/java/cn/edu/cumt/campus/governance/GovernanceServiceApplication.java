package cn.edu.cumt.campus.governance;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 模块 E 治理服务（反馈、限制、健康事件与运营报告）的 Spring Boot 启动入口。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class GovernanceServiceApplication {

    /**
     * 启动治理服务应用。
     *
     * @param args 入参 {@code args}
     */
    public static void main(String[] args) {
        SpringApplication.run(GovernanceServiceApplication.class, args);
    }
}
