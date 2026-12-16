package cn.edu.cumt.campus.search.domain.model;

import java.util.List;

/**
 * US-C-002 热点查询缓存的“投影派生候选基线”：仅包含 A 资格过滤 + B/E 座位评估后的候选教室。
 * minFree / sort / page / pageSize 在此基线上每次派生，筛选面板联动刷新不重新访问上游。
 * 仅在全部候选评估均为 FRESH 且带版本指纹时写入；stale/UNKNOWN/超预算等降级结果不缓存。
 */
public record CachedCandidateProjection(
        String fingerprint,
        List<RoomCandidate> candidates,
        List<UnavailableScope> unavailableScopes
) {
    public CachedCandidateProjection {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        unavailableScopes = unavailableScopes == null ? List.of() : List.copyOf(unavailableScopes);
    }
}
