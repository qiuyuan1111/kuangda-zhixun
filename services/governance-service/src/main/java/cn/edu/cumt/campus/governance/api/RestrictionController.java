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

@RestController
public class RestrictionController {

    private final RestrictionQueryService restrictionQueryService;

    public RestrictionController(RestrictionQueryService restrictionQueryService) {
        this.restrictionQueryService = restrictionQueryService;
    }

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
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
