package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.StatisticsItem;
import cn.edu.cumt.campus.governance.domain.StatisticsView;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.StatisticsRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDENTIFIER_LENGTH;

/**
 * 按教室/类型/状态聚合工单统计并校验分组总数一致性。
 */
@Service
public class StatisticsService {

    private static final Logger log = LoggerFactory.getLogger(StatisticsService.class);
    private static final Map<String, String> GROUP_COLUMNS = Map.of(
            "roomId", "room_id",
            "type", "problem_type",
            "status", "ticket_status");

    private final StudentAuthenticator authenticator;
    private final StatisticsRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    /**
     * 创建 {@link StatisticsService} 实例并注入所需依赖。
     *
     * @param authenticator 入参 {@code authenticator}
     * @param repository 入参 {@code repository}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param clock 入参 {@code clock}
     */
    public StatisticsService(
            StudentAuthenticator authenticator,
            StatisticsRepository repository,
            TransactionTemplate transactionTemplate,
            Clock clock
    ) {
        this.authenticator = authenticator;
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    /**
     * 按指定维度聚合工单统计并校验分组总数一致性。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param groupBy 分组维度（roomId/type/status）
     * @param roomIdText 请求中的教室标识文本
     * @param fromText 起始时间的 ISO-8601 文本
     * @param toText 结束时间的 ISO-8601 文本
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public StatisticsView statistics(
            String authorization,
            String groupBy,
            String roomIdText,
            String fromText,
            String toText,
            String traceId
    ) {
        requireAdmin(authorization);
        if (groupBy == null || groupBy.isBlank() || !GROUP_COLUMNS.containsKey(groupBy)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        String column = GROUP_COLUMNS.get(groupBy);
        String roomId = normalizeText(roomIdText, MAX_IDENTIFIER_LENGTH);
        Instant from = parseOptionalInstant(fromText);
        Instant to = parseOptionalInstant(toText);
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        StatisticsView result = transactionTemplate.execute(status -> {
            Instant snapshotAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
            Map<String, Long> counts = repository.countTicketsGroupedBy(column, roomId, from, to);
            long total = repository.countTickets(roomId, from, to);
            long groupedTotal = counts.values().stream().mapToLong(Long::longValue).sum();
            if (groupedTotal != total) {
                log.error("event=statistics_inconsistent traceId={} groupBy={} groupedTotal={} total={}",
                        traceId, groupBy, groupedTotal, total);
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            List<StatisticsItem> items = new ArrayList<>();
            for (Map.Entry<String, Long> entry : counts.entrySet()) {
                items.add(new StatisticsItem(entry.getKey(), entry.getValue()));
            }
            return new StatisticsView(DateTimeFormatter.ISO_INSTANT.format(snapshotAt), items);
        });
        log.info("event=statistics_query groupBy={} route=/api/v1/governance/statistics "
                + "traceId={} status=200 code=0 outcome=SUCCESS", groupBy, traceId);
        return result;
    }

    private StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_GOVERNANCE_ADMIN.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private String normalizeText(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return trimmed;
    }

    private Instant parseOptionalInstant(String value) {
        String text = normalizeText(value, MAX_IDENTIFIER_LENGTH);
        if (text == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }
}
