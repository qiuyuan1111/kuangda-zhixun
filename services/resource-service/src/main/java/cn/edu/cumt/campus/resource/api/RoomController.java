package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.EligibilityQueryUseCase;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/resource/rooms")
public class RoomController {

    private final EligibilityQueryUseCase eligibilityQueryUseCase;

    public RoomController(EligibilityQueryUseCase eligibilityQueryUseCase) {
        this.eligibilityQueryUseCase = eligibilityQueryUseCase;
    }

    /**
     * IF-A-01：开放资格清单查询
     */
    @GetMapping
    public ApiResponse<Map<String, Object>> listRoomEligibility(
            @RequestParam("date") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam("slot") String slot,
            @RequestParam(value = "building", required = false) String building,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                eligibilityQueryUseCase.listRoomEligibility(date, slot, building, page, pageSize)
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
}
