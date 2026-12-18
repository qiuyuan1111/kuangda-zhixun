package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;

/**
 * 模块 E 只读接口端口（IF-E-03 完整教室布局限制快照）。
 */
public interface GovernanceQueryPort {

    /**
     * IF-E-03：读取指定教室与布局版本的完整限制快照；不可读/无授权抛 UpstreamUnavailableException。
     */
    RestrictionSnapshot getRestrictionSnapshot(String roomId, Integer layoutVersion, String traceId);
}
