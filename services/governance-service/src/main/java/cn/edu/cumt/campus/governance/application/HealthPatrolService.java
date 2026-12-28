package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import cn.edu.cumt.campus.governance.domain.port.HealthPatrolProbe;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 健康事件定时巡检用例：调度所有已注册探针，将收集到的异常/恢复信号经健康诊断服务落库。
 */
@Service
public class HealthPatrolService {

    private static final Logger log = LoggerFactory.getLogger(HealthPatrolService.class);

    private final HealthDiagnosisService healthDiagnosisService;
    private final List<HealthPatrolProbe> probes;
    private final Clock clock;

    /**
     * 创建 {@link HealthPatrolService} 实例并注入所需依赖。
     *
     * @param healthDiagnosisService 健康诊断服务
     * @param probes 已注册的巡检探针列表（可为空）
     * @param clock 时钟
     */
    public HealthPatrolService(
            HealthDiagnosisService healthDiagnosisService,
            List<HealthPatrolProbe> probes,
            Clock clock
    ) {
        this.healthDiagnosisService = healthDiagnosisService;
        this.probes = probes == null ? List.of() : List.copyOf(probes);
        this.clock = clock;
    }

    /**
     * 执行一轮巡检并记录信号。
     *
     * @return 成功处理（新增/合并/恢复）的信号数量
     */
    public int patrolOnce() {
        Instant now = clock.instant();
        int processed = 0;
        for (HealthPatrolProbe probe : probes) {
            List<HealthSignal> signals;
            try {
                signals = probe.probe(now);
            } catch (RuntimeException e) {
                log.warn("event=health_patrol_probe_failed probe={} error={}",
                        probe.getClass().getSimpleName(), e.getMessage());
                continue;
            }
            if (signals == null || signals.isEmpty()) {
                continue;
            }
            for (HealthSignal signal : signals) {
                try {
                    Optional<HealthEvent> event = healthDiagnosisService.recordSignalInTransaction(signal);
                    if (event.isPresent()) {
                        processed++;
                    }
                } catch (ApiException e) {
                    log.warn("event=health_patrol_signal_rejected type={} error={}",
                            signal == null ? null : signal.healthType(), e.errorCode());
                }
            }
        }
        log.info("event=health_patrol_done probes={} processed={}", probes.size(), processed);
        return processed;
    }
}
