package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.FeedbackSubmissionResult;
import cn.edu.cumt.campus.governance.domain.FeedbackTicket;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.IdempotencyRecord;
import cn.edu.cumt.campus.governance.domain.ProblemType;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.TicketAudit;
import cn.edu.cumt.campus.governance.domain.TicketStatus;
import cn.edu.cumt.campus.governance.domain.port.EligibilityOutcome;
import cn.edu.cumt.campus.governance.domain.port.EligibilityVerifier;
import cn.edu.cumt.campus.governance.domain.port.FeedbackContextDecoder;
import cn.edu.cumt.campus.governance.domain.port.FeedbackRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.domain.port.TicketNumberGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 学生反馈提交用例，负责鉴权、上下文解密、资格校验、幂等重放与建单审计。
 */
@Service
public class FeedbackService {

    public static final String IDEMPOTENCY_OPERATION = "POST:feedbacks";

    private static final Logger log = LoggerFactory.getLogger(FeedbackService.class);
    private static final int MAX_DESCRIPTION_BYTES = 65535;
    private static final int MAX_TICKET_COLLISION_ATTEMPTS = 3;
    private static final String AUDIT_ACTION_CREATE = "CREATE";
    private static final String AUDIT_CONCLUSION_CREATE = "反馈提交建单";
    private static final String CREATE_AUDIT_SNAPSHOT = "{\"status\":\"PENDING\"}";

    private final StudentAuthenticator studentAuthenticator;
    private final FeedbackContextDecoder contextDecoder;
    private final EligibilityVerifier eligibilityVerifier;
    private final FeedbackRepository feedbackRepository;
    private final TicketNumberGenerator ticketNumberGenerator;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 创建 {@link FeedbackService} 实例并注入所需依赖。
     *
     * @param studentAuthenticator 入参 {@code studentAuthenticator}
     * @param contextDecoder 入参 {@code contextDecoder}
     * @param eligibilityVerifier 入参 {@code eligibilityVerifier}
     * @param feedbackRepository 入参 {@code feedbackRepository}
     * @param ticketNumberGenerator 入参 {@code ticketNumberGenerator}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param objectMapper 入参 {@code objectMapper}
     * @param clock 入参 {@code clock}
     */
    public FeedbackService(
            StudentAuthenticator studentAuthenticator,
            FeedbackContextDecoder contextDecoder,
            EligibilityVerifier eligibilityVerifier,
            FeedbackRepository feedbackRepository,
            TicketNumberGenerator ticketNumberGenerator,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.studentAuthenticator = studentAuthenticator;
        this.contextDecoder = contextDecoder;
        this.eligibilityVerifier = eligibilityVerifier;
        this.feedbackRepository = feedbackRepository;
        this.ticketNumberGenerator = ticketNumberGenerator;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 提交学生具体座位问题反馈（IF-E-01），完成鉴权、参数校验、幂等与建单。
     *
     * @param authorizationHeader Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param traceId X-Trace-Id 链路追踪标识
     * @param command 反馈提交命令
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public FeedbackSubmissionResult submit(
            String authorizationHeader,
            String idempotencyKey,
            String traceId,
            FeedbackSubmissionCommand command
    ) {
        long startedAt = System.nanoTime();
        StudentPrincipal principal = studentAuthenticator.authenticate(authorizationHeader);
        if (!principal.isStudent()) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        validateIdempotencyKey(idempotencyKey);
        Validation validated = validateCommand(command);
        String requestHash = hashRequest(validated);

        Optional<IdempotencyRecord> existing = feedbackRepository.findIdempotency(
                principal.userId(), IDEMPOTENCY_OPERATION, idempotencyKey);
        if (existing.isPresent()) {
            FeedbackSubmissionResult result = replay(existing.get(), requestHash);
            logOutcome(traceId, startedAt);
            return result;
        }

        FeedbackContext context = contextDecoder.decode(validated.ctx());
        if (!context.userId().equals(principal.userId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        if (validated.type() == ProblemType.STATE_MISMATCH && context.observedAt() == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }

        EligibilityOutcome outcome = eligibilityVerifier.verify(context, traceId);
        switch (outcome) {
            case AVAILABLE -> {
            }
            case ROOM_UNAVAILABLE -> throw new ApiException(ErrorCode.ROOM_UNAVAILABLE);
            case ROOM_NOT_FOUND -> throw new ApiException(ErrorCode.NOT_FOUND);
            case INVALID_REQUEST -> throw new ApiException(ErrorCode.BAD_REQUEST);
            case DEPENDENCY_UNAVAILABLE -> throw new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE);
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        for (int attempt = 0; attempt < MAX_TICKET_COLLISION_ATTEMPTS; attempt++) {
            String ticketNo = ticketNumberGenerator.next(now);
            FeedbackSubmissionResult result = FeedbackSubmissionResult.pending(ticketNo, now);
            IdempotencyRecord record = new IdempotencyRecord(
                    principal.userId(), IDEMPOTENCY_OPERATION, idempotencyKey, requestHash, result);
            FeedbackTicket ticket = new FeedbackTicket(
                    ticketNo,
                    principal.userId(),
                    context.roomId(),
                    context.layoutVersion(),
                    context.posId(),
                    validated.type(),
                    validated.description(),
                    TicketStatus.PENDING.name(),
                    context.observedAt(),
                    context.source(),
                    now,
                    traceId
            );
            TicketAudit audit = new TicketAudit(
                    ticketNo,
                    principal.userId(),
                    AUDIT_ACTION_CREATE,
                    TicketStatus.PENDING.name(),
                    CREATE_AUDIT_SNAPSHOT,
                    AUDIT_CONCLUSION_CREATE,
                    now,
                    traceId
            );
            try {
                transactionTemplate.executeWithoutResult(status -> feedbackRepository.save(record, ticket, audit));
                logOutcome(traceId, startedAt);
                return result;
            } catch (DuplicateKeyException duplicate) {
                Optional<IdempotencyRecord> concurrent = feedbackRepository.findIdempotency(
                        principal.userId(), IDEMPOTENCY_OPERATION, idempotencyKey);
                if (concurrent.isPresent()) {
                    FeedbackSubmissionResult resultAfterRace = replay(concurrent.get(), requestHash);
                    logOutcome(traceId, startedAt);
                    return resultAfterRace;
                }
            }
        }
        throw new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE);
    }

    private Validation validateCommand(FeedbackSubmissionCommand command) {
        if (command == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        String ctx = command.ctx();
        if (ctx == null || ctx.isEmpty()) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        ProblemType type = ProblemType.fromApi(command.type())
                .orElseThrow(() -> new ApiException(ErrorCode.BAD_REQUEST));
        String description = command.description();
        if (description == null || description.isEmpty() || description.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (description.getBytes(StandardCharsets.UTF_8).length > MAX_DESCRIPTION_BYTES) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return new Validation(ctx, type, description);
    }

    private void validateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isEmpty()
                || idempotencyKey.length() > GovernanceConstants.MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private String hashRequest(Validation command) {
        Map<String, String> canonical = new LinkedHashMap<>();
        canonical.put("ctx", command.ctx());
        canonical.put("type", command.type().name());
        canonical.put("description", command.description());
        try {
            byte[] payload = objectMapper.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8);
            byte[] digest = MessageDigest.getInstance(GovernanceConstants.SHA_256).digest(payload);
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private FeedbackSubmissionResult replay(IdempotencyRecord record, String requestHash) {
        if (!record.requestHash().equals(requestHash)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (record.response() == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        return record.response();
    }

    private void logOutcome(String traceId, long startedAt) {
        long durationMs = (System.nanoTime() - startedAt) / 1_000_000L;
        log.info("event=feedback_submit route=/api/v1/governance/feedbacks traceId={} "
                + "status=200 code=0 durationMs={} outcome=SUCCESS", traceId, durationMs);
    }

    private record Validation(String ctx, ProblemType type, String description) {
    }
}
