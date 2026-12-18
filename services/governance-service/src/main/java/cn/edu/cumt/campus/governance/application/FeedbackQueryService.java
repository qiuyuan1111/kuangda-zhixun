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

@Service
public class FeedbackQueryService {

    private static final Logger log = LoggerFactory.getLogger(FeedbackQueryService.class);
    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    private final StudentAuthenticator studentAuthenticator;
    private final FeedbackRepository feedbackRepository;

    public FeedbackQueryService(StudentAuthenticator studentAuthenticator, FeedbackRepository feedbackRepository) {
        this.studentAuthenticator = studentAuthenticator;
        this.feedbackRepository = feedbackRepository;
    }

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
        log.info("event=feedback_mine_list route=/api/v1/governance/feedbacks/mine traceId={} status=200 code=0 durationMs={} outcome=SUCCESS",
                traceId, durationMs);
        return result;
    }
}
