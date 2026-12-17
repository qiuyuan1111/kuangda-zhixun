package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.RestrictionItem;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotState;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotView;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.domain.port.TicketWorkflowRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
public class RestrictionQueryService {

    private static final Logger log = LoggerFactory.getLogger(RestrictionQueryService.class);

    private final StudentAuthenticator authenticator;
    private final TicketWorkflowRepository repository;

    public RestrictionQueryService(StudentAuthenticator authenticator, TicketWorkflowRepository repository) {
        this.authenticator = authenticator;
        this.repository = repository;
    }

    public RestrictionSnapshotView getRestrictions(
            String authorization,
            String roomId,
            Integer layoutVersion,
            String traceId
    ) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!"SERVICE_C".equals(principal.role()) && !"SERVICE_D".equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        if (roomId == null || roomId.isBlank() || roomId.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (layoutVersion == null || layoutVersion < 1) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        RestrictionSnapshotState state = repository.findSnapshotState(roomId, layoutVersion)
                .orElseThrow(() -> new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE));
        List<RestrictionItem> items = repository.findActiveRestrictions(roomId, layoutVersion);
        log.info("event=restriction_snapshot route=/api/v1/governance/restrictions traceId={} status=200 code=0 outcome=SUCCESS",
                traceId);
        return new RestrictionSnapshotView(
                items,
                roomId,
                layoutVersion,
                state.snapshotVersion(),
                DateTimeFormatter.ISO_INSTANT.format(state.updatedAt()));
    }
}
