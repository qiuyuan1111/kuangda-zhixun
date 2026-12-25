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

@RestController
public class StatisticsController {

    private final StatisticsService statisticsService;

    public StatisticsController(StatisticsService statisticsService) {
        this.statisticsService = statisticsService;
    }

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
        return ResponseEntity.ok().body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
