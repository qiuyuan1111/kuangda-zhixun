package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.api.dto.ApiResponse;
import cn.edu.cumt.campus.search.api.dto.NearbyDataDto;
import cn.edu.cumt.campus.search.api.dto.NearbyItemDto;
import cn.edu.cumt.campus.search.api.dto.TargetBuildingDto;
import cn.edu.cumt.campus.search.api.dto.UnavailableScopeDto;
import cn.edu.cumt.campus.search.application.NearbySearchService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * IF-C-04 GET /api/v1/search/nearby —— 两级就近检索、顺延至多 2 栋与楼内候选排序接口。
 */
@RestController
@RequestMapping("/api/v1/search")
public class NearbyController {

    private final NearbySearchService nearbySearchService;
    private final UserRateLimiter rateLimiter;

    public NearbyController(NearbySearchService nearbySearchService, UserRateLimiter rateLimiter) {
        this.nearbySearchService = nearbySearchService;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/nearby")
    public ApiResponse<NearbyDataDto> nearby(
            @RequestParam(name = "fromBuilding", required = false) String fromBuilding,
            @RequestParam(name = "arriveAt", required = false) String arriveAtRaw,
            @RequestParam(name = "travelMode", required = false) String travelModeRaw,
            @RequestParam(name = "sameBuildingOnly", required = false) String sameBuildingOnlyRaw,
            @RequestParam(name = "anonymousSessionId", required = false) String anonymousSessionId
    ) {
        AuthContext.Principal principal = AuthContext.get();
        String traceId = principal != null && principal.traceId() != null
                ? principal.traceId() : UUID.randomUUID().toString();

        if (principal == null || principal.role() == null || !"STUDENT".equals(principal.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅普通学生可调用就近检索");
        }
        if (!rateLimiter.tryAcquire(principal.operatorId())) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "请求过于频繁，请稍后重试");
        }

        if (fromBuilding == null || fromBuilding.isBlank() || fromBuilding.trim().length() > 64) {
            throw new BizException(ErrorCode.BAD_REQUEST, "fromBuilding 必填且长度须为 1~64");
        }
        if (anonymousSessionId == null || anonymousSessionId.isBlank()
                || anonymousSessionId.trim().length() > 128) {
            throw new BizException(ErrorCode.BAD_REQUEST, "anonymousSessionId 必填且长度须为 1~128");
        }
        OffsetDateTime arriveAt = parseArriveAt(arriveAtRaw);
        TravelMode travelMode = parseTravelMode(travelModeRaw);
        boolean sameBuildingOnly = parseBoolean(sameBuildingOnlyRaw, "sameBuildingOnly");

        NearbyQuery query = new NearbyQuery(
                fromBuilding.trim(), arriveAt, travelMode, sameBuildingOnly, anonymousSessionId.trim());
        NearbyResult result = nearbySearchService.query(query, traceId);

        List<TargetBuildingDto> targetBuildings = new ArrayList<>();
        for (NearbyBuilding building : result.targetBuildings()) {
            targetBuildings.add(new TargetBuildingDto(
                    building.buildingId(), building.buildingName(),
                    building.walkMinutes(), building.rideMinutes(), building.pathSource()));
        }
        List<NearbyItemDto> items = new ArrayList<>();
        for (NearbyRoomItem item : result.items()) {
            items.add(new NearbyItemDto(
                    item.roomId(), item.building(), item.floor(), item.roomNo(), item.eligibility(),
                    item.freeSeatNow(), item.freeSeatLow(), item.freeSeatHigh(),
                    item.seatProbability(), item.horizon(), item.basis(),
                    item.selectedCount(), item.sortRule()));
        }
        List<UnavailableScopeDto> scopes = new ArrayList<>();
        if (result.unavailableScopes() != null) {
            result.unavailableScopes().forEach(s -> scopes.add(new UnavailableScopeDto(
                    s.campus(), s.buildingId(), s.venueCategory(), s.date(), s.periodPair(), s.reason())));
        }
        NearbyDataDto data = new NearbyDataDto(
                result.recommendId(), targetBuildings, items, result.degradeReason(),
                result.tideRuleVersion(), result.floorCostVersion(),
                result.generatedAt(), result.expiresAt(), scopes);
        return ApiResponse.ok(data, result.message(), traceId);
    }

    private static OffsetDateTime parseArriveAt(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "arriveAt 格式非法（ISO 8601 带时区）");
        }
        try {
            return OffsetDateTime.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "arriveAt 格式非法（ISO 8601 带时区）");
        }
    }

    private static TravelMode parseTravelMode(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if ("WALK".equals(value)) {
            return TravelMode.WALK;
        }
        if ("RIDE".equals(value)) {
            return TravelMode.RIDE;
        }
        throw new BizException(ErrorCode.BAD_REQUEST, "travelMode 非枚举值（WALK/RIDE）");
    }

    private static boolean parseBoolean(String raw, String name) {
        if (raw == null) {
            return false;
        }
        String value = raw.trim();
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        throw new BizException(ErrorCode.BAD_REQUEST, name + " 非布尔值");
    }
}