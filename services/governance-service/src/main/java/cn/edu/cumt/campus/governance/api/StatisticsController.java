package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.StatisticsService;
import cn.edu.cumt.campus.governance.domain.StatisticsView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 故障与异常分类统计查询接口（E-API-19）。
 */
@RestController
public class StatisticsController {

    private final StatisticsService statisticsService;

    /**
     * 创建 {@link StatisticsController} 实例并注入所需依赖。
     *
     * @param statisticsService 入参 {@code statisticsService}
     */
    public StatisticsController(StatisticsService statisticsService) {
        this.statisticsService = statisticsService;
    }

    /**
     * 按指定维度查询故障与异常分类统计（E-API-19）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param groupBy 分组维度（roomId/type/status）
     * @param roomId 教室标识
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/api/v1/governance/statistics", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<StatisticsView>> statistics(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "groupBy", required = false) String groupBy,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        StatisticsView result = statisticsService.statistics(
                authorization, groupBy, roomId, from, to, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }
}
