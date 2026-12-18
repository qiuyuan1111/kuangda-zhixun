package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.api.dto.ApiResponse;
import cn.edu.cumt.campus.search.api.dto.RoomItemDto;
import cn.edu.cumt.campus.search.api.dto.RoomListDataDto;
import cn.edu.cumt.campus.search.api.dto.UnavailableScopeDto;
import cn.edu.cumt.campus.search.application.CandidateQueryService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * IF-C-01 GET /api/v1/search/rooms —— 按日期、时段、教学楼、最低可推荐空座数查询候选教室并分页。
 */
@RestController
@RequestMapping("/api/v1/search")
public class RoomController {

    private final CandidateQueryService candidateQueryService;
    private final UserRateLimiter rateLimiter;

    public RoomController(CandidateQueryService candidateQueryService, UserRateLimiter rateLimiter) {
        this.candidateQueryService = candidateQueryService;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/rooms")
    public ApiResponse<RoomListDataDto> listRooms(
            @RequestParam(name = "date", required = false) String dateRaw,
            @RequestParam(name = "slot", required = false) String slot,
            @RequestParam(name = "building", required = false) String building,
            @RequestParam(name = "minFree", required = false) String minFreeRaw,
            @RequestParam(name = "sort", required = false) String sort,
            @RequestParam(name = "page", required = false) String pageRaw,
            @RequestParam(name = "pageSize", required = false) String pageSizeRaw
    ) {
        AuthContext.Principal principal = AuthContext.get();
        String traceId = principal != null && principal.traceId() != null
                ? principal.traceId() : UUID.randomUUID().toString();

        if (principal == null || principal.role() == null || !"STUDENT".equals(principal.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅普通学生可调用候选教室查询");
        }
        if (!rateLimiter.tryAcquire(principal.operatorId())) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "请求过于频繁，请稍后重试");
        }

        LocalDate date = parseDate(dateRaw);
        if (slot == null || slot.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填参数: slot");
        }
        if (building != null && (building.isBlank() || building.trim().length() > 16)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "building 长度非法（1~16）");
        }
        int minFree = parseInt(minFreeRaw, 0, "minFree");
        if (minFree < 0 || minFree > 200) {
            throw new BizException(ErrorCode.BAD_REQUEST, "minFree 越界（0~200）");
        }
        String sortValue = sort == null || sort.isBlank() ? SortOption.FREE_DESC.name() : sort;
        if (!SortOption.isValid(sortValue)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "sort 非枚举值");
        }
        int page = parseInt(pageRaw, 1, "page");
        if (page < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "page 必须 >= 1");
        }
        int pageSize = parseInt(pageSizeRaw, 20, "pageSize");
        if (pageSize < 1 || pageSize > 100) {
            throw new BizException(ErrorCode.BAD_REQUEST, "pageSize 越界（1~100）");
        }

        CandidateQuery query = new CandidateQuery(
                date, slot.trim(), building == null ? null : building.trim(),
                minFree, sortValue, page, pageSize);
        RoomListResult result = candidateQueryService.query(query, traceId);

        List<RoomItemDto> items = new ArrayList<>();
        for (RoomCandidate c : result.items()) {
            items.add(new RoomItemDto(
                    c.roomId(), c.building(), c.floor(), c.roomNo(), c.eligibility(),
                    c.noticeSlot(), c.recommendableFree(), c.latestCaptureTime(),
                    c.stale() == null ? null : c.stale().name(), c.sortRule()
            ));
        }
        List<UnavailableScopeDto> scopes = new ArrayList<>();
        if (result.unavailableScopes() != null) {
            result.unavailableScopes().forEach(s -> scopes.add(new UnavailableScopeDto(
                    s.campus(), s.buildingId(), s.venueCategory(), s.date(), s.periodPair(), s.reason())));
        }
        RoomListDataDto data = new RoomListDataDto(
                items, result.page(), result.pageSize(), result.total(), result.sortRule(), scopes);
        return ApiResponse.ok(data, traceId);
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填参数: date");
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "date 格式非法（YYYY-MM-DD）");
        }
    }

    private static int parseInt(String raw, int defaultValue, String name) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, name + " 格式非法");
        }
    }
}
