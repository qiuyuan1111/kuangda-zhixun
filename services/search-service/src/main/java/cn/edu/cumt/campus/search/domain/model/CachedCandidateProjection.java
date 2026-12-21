package cn.edu.cumt.campus.search.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * US-C-002 热点查询缓存的“投影派生候选基线”：仅包含 A 资格过滤 + B/E 座位评估后的候选教室。
 * minFree / sort / page / pageSize 在此基线上每次派生，筛选面板联动刷新不重新访问上游。
 *
 * <p>PR #265 评审返工：不缓存空结果；记录 A 资格快照、B 监测与 E 限制快照的实际获取时间，
 * 命中热点缓存时分别按 eligibility / monitor / restriction 投影 TTL 校验，
 * 热点缓存不得放大 A/E/B 只读投影的有效期（A 资格、临时关闭、unavailableScopes 与 E 暂停推荐
 * 变更最长在对应投影 TTL 内生效）。</p>
 */
public record CachedCandidateProjection(
        String fingerprint,
        Instant eligibilityFetchedAt,
        Instant monitorFetchedAt,
        Instant restrictionFetchedAt,
        List<RoomCandidate> candidates,
        List<UnavailableScope> unavailableScopes
) {
    public CachedCandidateProjection {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        unavailableScopes = unavailableScopes == null ? List.of() : List.copyOf(unavailableScopes);
    }
}