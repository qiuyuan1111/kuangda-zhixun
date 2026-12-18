package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.MonitorFrame;

import java.util.Optional;

/**
 * 模块 B 只读接口端口（IF-B-02）。
 */
public interface MonitorQueryPort {

    /**
     * IF-B-02：读取教室最新状态；无快照返回 Optional.empty()；依赖不可用抛 UpstreamUnavailableException。
     */
    Optional<MonitorFrame> getLatestState(String roomId, String traceId);
}
