package cn.edu.cumt.campus.search.domain.model;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * IF-C-04 NearbyData 结果。
 *
 * <p>message 不进入 NearbyData 字段，仅承载 IF-C-04 响应外层文案：正常为 success；
 * 超载回退最近一次同键缓存时为“当前高峰，已为你展示最近一次结果”（NFR-C-018）。</p>
 */
public record NearbyResult(
        String recommendId,
        List<NearbyBuilding> targetBuildings,
        List<NearbyRoomItem> items,
        List<String> degradeReason,
        String tideRuleVersion,
        String floorCostVersion,
        OffsetDateTime generatedAt,
        OffsetDateTime expiresAt,
        List<UnavailableScope> unavailableScopes,
        String message
) {

    public static final String DEFAULT_MESSAGE = "success";
    public static final String OVERLOAD_MESSAGE = "当前高峰，已为你展示最近一次结果";

    public NearbyResult(String recommendId,
                        List<NearbyBuilding> targetBuildings,
                        List<NearbyRoomItem> items,
                        List<String> degradeReason,
                        String tideRuleVersion,
                        String floorCostVersion,
                        OffsetDateTime generatedAt,
                        OffsetDateTime expiresAt,
                        List<UnavailableScope> unavailableScopes) {
        this(recommendId, targetBuildings, items, degradeReason, tideRuleVersion, floorCostVersion,
                generatedAt, expiresAt, unavailableScopes, DEFAULT_MESSAGE);
    }
}