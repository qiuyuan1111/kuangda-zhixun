package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotData;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotView;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.domain.port.TicketWorkflowRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;

/**
 * 向 C/D 服务提供推荐限制快照查询用例。
 */
@Service
public class RestrictionQueryService {

    private static final Logger log = LoggerFactory.getLogger(RestrictionQueryService.class);

    private final StudentAuthenticator authenticator;
    private final TicketWorkflowRepository repository;

    /**
     * 创建 {@link RestrictionQueryService} 实例并注入所需依赖。
     *
     * @param authenticator 入参 {@code authenticator}
     * @param repository 入参 {@code repository}
     */
    public RestrictionQueryService(StudentAuthenticator authenticator, TicketWorkflowRepository repository) {
        this.authenticator = authenticator;
        this.repository = repository;
    }

    /**
     * 查询当前限制快照，仅允许 SERVICE_C/SERVICE_D 访问。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public RestrictionSnapshotView getRestrictions(
            String authorization,
            String roomId,
            Integer layoutVersion,
            String traceId
    ) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_SERVICE_C.equals(principal.role())
                && !GovernanceConstants.ROLE_SERVICE_D.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        if (roomId == null || roomId.isBlank()
                || roomId.length() > GovernanceConstants.MAX_IDENTIFIER_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (layoutVersion == null || layoutVersion < 1) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        RestrictionSnapshotData snapshot = repository.findRestrictionSnapshot(roomId, layoutVersion)
                .orElseThrow(() -> new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE));
        log.info("event=restriction_snapshot route=/api/v1/governance/restrictions traceId={} "
                + "status=200 code=0 outcome=SUCCESS", traceId);
        return new RestrictionSnapshotView(
                snapshot.items(),
                roomId,
                layoutVersion,
                snapshot.state().snapshotVersion(),
                DateTimeFormatter.ISO_INSTANT.format(snapshot.state().updatedAt()));
    }
}
