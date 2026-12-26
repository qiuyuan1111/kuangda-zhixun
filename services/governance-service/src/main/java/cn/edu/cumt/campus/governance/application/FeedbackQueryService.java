package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.MyFeedbackPage;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.TicketStatus;
import cn.edu.cumt.campus.governance.domain.port.FeedbackRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.DEFAULT_PAGE;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.DEFAULT_PAGE_SIZE;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_PAGE_SIZE;

/**
 * 学生本人反馈进度分页查询用例。
 */
@Service
public class FeedbackQueryService {

    private static final Logger log = LoggerFactory.getLogger(FeedbackQueryService.class);

    private final StudentAuthenticator studentAuthenticator;
    private final FeedbackRepository feedbackRepository;

    /**
     * 创建 {@link FeedbackQueryService} 实例并注入所需依赖。
     *
     * @param studentAuthenticator 入参 {@code studentAuthenticator}
     * @param feedbackRepository 入参 {@code feedbackRepository}
     */
    public FeedbackQueryService(StudentAuthenticator studentAuthenticator, FeedbackRepository feedbackRepository) {
        this.studentAuthenticator = studentAuthenticator;
        this.feedbackRepository = feedbackRepository;
    }

    /**
     * 分页查询当前学生本人的反馈进度列表。
     *
     * @param authorizationHeader Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param status 状态过滤条件
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public MyFeedbackPage listMine(
            String authorizationHeader,
            Integer page,
            Integer pageSize,
            String status,
            String traceId
    ) {
        long startedAt = System.nanoTime();
        StudentPrincipal principal = studentAuthenticator.authenticate(authorizationHeader);
        if (!principal.isStudent()) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        int normalizedPage = page == null ? DEFAULT_PAGE : page;
        int normalizedPageSize = pageSize == null ? DEFAULT_PAGE_SIZE : pageSize;
        if (normalizedPage < 1) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (normalizedPageSize < 1 || normalizedPageSize > MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        TicketStatus statusFilter = null;
        if (status != null) {
            statusFilter = TicketStatus.fromApi(status)
                    .orElseThrow(() -> new ApiException(ErrorCode.BAD_REQUEST));
        }
        MyFeedbackPage result = feedbackRepository.findMine(
                principal.userId(), statusFilter, normalizedPage, normalizedPageSize);
        long durationMs = (System.nanoTime() - startedAt) / 1_000_000L;
        log.info("event=feedback_mine_list route=/api/v1/governance/feedbacks/mine traceId={} "
                + "status=200 code=0 durationMs={} outcome=SUCCESS", traceId, durationMs);
        return result;
    }
}
