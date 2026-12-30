package cn.edu.cumt.campus.search.domain.model.agent;

import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * IF-C-02 tide 事件载荷，与 IF-C-04 NearbyData 的 9 个顶层字段严格一致。
 * NearbyResult.message 属于 HTTP 外层响应，不进入本事件。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AgentTidePayload(
        String recommendId,
        List<NearbyBuilding> targetBuildings,
        List<NearbyRoomItem> items,
        List<String> degradeReason,
        String tideRuleVersion,
        String floorCostVersion,
        OffsetDateTime generatedAt,
        OffsetDateTime expiresAt,
        List<UnavailableScope> unavailableScopes
) {
    public static AgentTidePayload from(NearbyResult result) {
        return new AgentTidePayload(
                result.recommendId(), result.targetBuildings(), result.items(), result.degradeReason(),
                result.tideRuleVersion(), result.floorCostVersion(), result.generatedAt(), result.expiresAt(),
                result.unavailableScopes());
    }

    public AgentTidePayload withSelection(List<NearbyBuilding> selectedBuildings, List<NearbyRoomItem> selectedItems) {
        return new AgentTidePayload(recommendId, selectedBuildings, selectedItems, degradeReason,
                tideRuleVersion, floorCostVersion, generatedAt, expiresAt, unavailableScopes);
    }
}
