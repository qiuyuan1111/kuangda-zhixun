package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.ResourceManagementUseCase;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 楼栋台账管理接口（IF-A-12 / A-API-13 / IF-A-08）。
 */
@RestController
@RequestMapping("/api/v1/resource/buildings")
public class BuildingController {

    private final ResourceManagementUseCase resourceManagementUseCase;

    public BuildingController(ResourceManagementUseCase resourceManagementUseCase) {
        this.resourceManagementUseCase = resourceManagementUseCase;
    }

    /**
     * IF-A-12：获取启用楼栋名称与类型清单
     */
    @GetMapping
    public ApiResponse<Map<String, Object>> listBuildings(
            @RequestParam(value = "includeDisabled", defaultValue = "false") boolean includeDisabled) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.listBuildings(includeDisabled)
        );
    }

    /**
     * A-API-13：新增楼栋基础信息
     */
    @PostMapping
    public ApiResponse<Map<String, Object>> createBuilding(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.createBuilding(body, idempotencyKey)
        );
    }

    /**
     * IF-A-08：教学楼停用或重新启用
     */
    @PatchMapping("/{buildingId}")
    public ApiResponse<Map<String, Object>> patchBuildingStatus(
            @PathVariable("buildingId") String buildingId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(
                AuthContext.getTraceId(),
                resourceManagementUseCase.patchBuildingStatus(buildingId, body, idempotencyKey)
        );
    }
}
