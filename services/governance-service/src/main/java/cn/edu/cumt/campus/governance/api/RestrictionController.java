package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.RestrictionQueryService;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 推荐限制同步快照查询接口（IF-E-03）。
 */
@RestController
public class RestrictionController {

    private final RestrictionQueryService restrictionQueryService;

    /**
     * 创建 {@link RestrictionController} 实例并注入所需依赖。
     *
     * @param restrictionQueryService 入参 {@code restrictionQueryService}
     */
    public RestrictionController(RestrictionQueryService restrictionQueryService) {
        this.restrictionQueryService = restrictionQueryService;
    }

    /**
     * 查询当前生效的推荐限制快照（IF-E-03）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/api/v1/governance/restrictions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RestrictionSnapshotView>> restrictions(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "layoutVersion", required = false) Integer layoutVersion,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        RestrictionSnapshotView result = restrictionQueryService.getRestrictions(
                authorization, roomId, layoutVersion, traceId);
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }
}
