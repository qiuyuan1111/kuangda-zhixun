package cn.edu.cumt.campus.governance.infrastructure.patrol;

import cn.edu.cumt.campus.governance.application.HealthPatrolService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * FR-E-009 健康定时巡检调度器；由配置开关控制是否启用。
 */
@Component
@ConditionalOnProperty(
        prefix = "campus.governance.health",
        name = "patrol-enabled",
        havingValue = "true"
)
public class HealthPatrolScheduler {

    private static final Logger log = LoggerFactory.getLogger(HealthPatrolScheduler.class);

    private final HealthPatrolService healthPatrolService;

    /**
     * 创建 {@link HealthPatrolScheduler} 实例并注入所需依赖。
     *
     * @param healthPatrolService 健康巡选用例服务
     */
    public HealthPatrolScheduler(HealthPatrolService healthPatrolService) {
        this.healthPatrolService = healthPatrolService;
    }

    /**
     * 定时执行一轮健康巡检。
     */
    @Scheduled(
            fixedDelayString = "${campus.governance.health.patrol-interval-ms:5000}",
            initialDelayString = "${campus.governance.health.patrol-initial-delay-ms:5000}"
    )
    public void patrol() {
        try {
            healthPatrolService.patrolOnce();
        } catch (RuntimeException e) {
            log.warn("event=health_patrol_failed error={}", e.getMessage());
        }
    }
}
