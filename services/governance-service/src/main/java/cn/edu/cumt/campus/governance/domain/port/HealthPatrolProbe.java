package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.HealthSignal;

import java.time.Instant;
import java.util.List;

/**
 * 健康巡检探针端口：由外部适配器或测试替身实现，返回本轮巡检发现的异常或恢复信号。
 */
public interface HealthPatrolProbe {

    /**
     * 执行一次巡检探测。
     *
     * @param now 本轮巡检时刻（UTC）
     * @return 健康信号列表；无信号时返回空列表
     */
    List<HealthSignal> probe(Instant now);
}
