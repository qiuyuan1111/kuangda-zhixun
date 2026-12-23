package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.EligibilityQueryUseCase;
import cn.edu.cumt.campus.resource.application.ResourceManagementUseCase;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * 教室资源、开放资格与无编号座位布局接口（IF-A-01 / 02 / 03 / 09 与 A-API-14 / 15 / 16）。
 */
@RestController
@RequestMapping("/api/v1/resource/rooms")
public class RoomController {

    private static final String DEFAULT_PAGE = "1";
    private static final String DEFAULT_PAGE_SIZE = "20";

    private final EligibilityQueryUseCase eligibilityQueryUseCase;
    private final ResourceManagementUseCase resourceManagementUseCase;

    public RoomController(EligibilityQueryUseCase eligibilityQueryUseCase,
                          ResourceManagementUseCase resourceManagementUseCase) {
        this.eligibilityQueryUseCase = eligibilityQueryUseCase;
        this.resourceManagementUseCase = resourceManagementUseCase;
    }

    /**
     * IF-A-01：开放资格清单查询
     */
    @GetMapping
    public ApiResponse<Map<String, Object>> listRoomEligibility(
            @RequestParam("date") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam("slot") String slot,
            @RequestParam(value = "building", required = false) String building,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                eligibilityQueryUseCase.listRoomEligibility(date, slot, building, page, pageSize)
        );
    }

    /**
     * A-API-14：新增教室基础台账
     */
    @PostMapping
    public ApiResponse<Map<String, Object>> createClassroom(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.createClassroom(body, idempotencyKey)
        );
    }

    /**
     * IF-A-02：单间教室自习资格校验
     */
    @GetMapping("/{roomId}/eligibility")
    public ApiResponse<Map<String, Object>> getRoomEligibility(
            @PathVariable("roomId") String roomId,
            @RequestParam("date") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam("slot") String slot) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                eligibilityQueryUseCase.getRoomEligibility(roomId, date, slot)
        );
    }

    /**
     * IF-A-09：教室启停与临时关闭/恢复管理
     */
    @PatchMapping("/{roomId}")
    public ApiResponse<Map<String, Object>> patchRoomStatus(
            @PathVariable("roomId") String roomId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.patchRoomStatus(roomId, body, idempotencyKey)
        );
    }

    /**
     * IF-A-03：获取教室座位布局与内部位置标识
     */
    @GetMapping("/{roomId}/layout")
    public ApiResponse<Map<String, Object>> getRoomLayout(
            @PathVariable("roomId") String roomId,
            @RequestParam(value = "version", required = false) Integer version) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.getRoomLayout(roomId, version)
        );
    }

    /**
     * A-API-15：查询教室座位布局版本历史
     */
    @GetMapping("/{roomId}/layouts")
    public ApiResponse<Map<String, Object>> listRoomLayouts(@PathVariable("roomId") String roomId) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.listRoomLayouts(roomId)
        );
    }

    /**
     * A-API-16：发布新版无编号座位布局
     */
    @PostMapping("/{roomId}/layouts")
    public ApiResponse<Map<String, Object>> publishRoomLayout(
            @PathVariable("roomId") String roomId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.publishRoomLayout(roomId, body, idempotencyKey)
        );
    }
}
