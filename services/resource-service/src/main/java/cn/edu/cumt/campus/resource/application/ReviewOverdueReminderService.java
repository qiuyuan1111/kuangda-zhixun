package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * BR-A-021：待审公告 60 分钟核验逾期扫描与健康告警提醒服务。
 * 原子将 overdue_notified 置为 true（不递增管理员乐观锁 reviewVersion），同事务写入 REVIEW_OVERDUE Outbox 事件与审计日志。
 */
@Service
public class ReviewOverdueReminderService {

    private static final Logger log = LoggerFactory.getLogger(ReviewOverdueReminderService.class);

    private final NoticeRepository noticeRepository;
    private final EventPublisher eventPublisher;
    private final ResourceAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;
    private final Clock clock;

    @Autowired
    public ReviewOverdueReminderService(NoticeRepository noticeRepository,
                                        EventPublisher eventPublisher,
                                        ResourceAuditLogRepository auditLogRepository,
                                        ObjectMapper objectMapper,
                                        PlatformTransactionManager transactionManager) {
        this(noticeRepository, eventPublisher, auditLogRepository, objectMapper, transactionManager, Clock.systemUTC());
    }

    public ReviewOverdueReminderService(NoticeRepository noticeRepository,
                                        EventPublisher eventPublisher,
                                        ResourceAuditLogRepository auditLogRepository,
                                        ObjectMapper objectMapper,
                                        PlatformTransactionManager transactionManager,
                                        Clock clock) {
        this.noticeRepository = noticeRepository;
        this.eventPublisher = eventPublisher;
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
        this.txTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${campus.resource.review.overdue-check-interval-ms:60000}",
            initialDelayString = "${campus.resource.review.overdue-initial-delay-ms:60000}"
    )
    public int scanAndNotifyOverdue() {
        Instant now = clock.instant();
        List<NoticeEntity> dueList = noticeRepository
                .findByStatusAndOverdueNotifiedFalseAndReviewDueAtLessThanEqualOrderByReviewDueAtAsc(
                        "PENDING_REVIEW", now);
        if (dueList.isEmpty()) {
            return 0;
        }
        int notified = 0;
        for (NoticeEntity candidate : dueList) {
            Boolean sent = txTemplate.execute(status -> {
                int updated = noticeRepository.markOverdueNotifiedIfPending(candidate.getId(), now);
                if (updated != 1) {
                    return Boolean.FALSE;
                }
                String traceId = UUID.randomUUID().toString();
                eventPublisher.publishHealthNotice(
                        "REVIEW_OVERDUE",
                        candidate.getCampus(),
                        candidate.getBuildingId(),
                        candidate.getVenueCategory(),
                        candidate.getTargetDate(),
                        candidate.getPeriodPair(),
                        "REVIEW_OVERDUE",
                        candidate.getTaskId(),
                        candidate.getNoticeId(),
                        now,
                        null,
                        traceId
                );
                writeAudit(candidate, now, traceId);
                return Boolean.TRUE;
            });
            if (Boolean.TRUE.equals(sent)) {
                notified++;
                log.warn("待审公告核验逾期已发送 REVIEW_OVERDUE 告警 noticeId={} buildingId={} dueAt={}",
                        candidate.getNoticeId(), candidate.getBuildingId(), candidate.getReviewDueAt());
            }
        }
        return notified;
    }

    private void writeAudit(NoticeEntity notice, Instant now, String traceId) {
        try {
            ResourceAuditLogEntity audit = new ResourceAuditLogEntity();
            audit.setAuditId(UUID.randomUUID().toString());
            audit.setEventCategory("HEALTH_ALERT");
            audit.setActionType("NOTICE_REVIEW_OVERDUE");
            audit.setTargetType("NOTICE");
            audit.setTargetId(notice.getNoticeId());
            audit.setNoticeId(notice.getNoticeId());
            audit.setTaskId(notice.getTaskId());
            audit.setBeforeSnapshot(objectMapper.writeValueAsString(Map.of(
                    "status", "PENDING_REVIEW",
                    "overdueNotified", false,
                    "reviewDueAt", notice.getReviewDueAt().toString()
            )));
            audit.setAfterSnapshot(objectMapper.writeValueAsString(Map.of(
                    "status", "PENDING_REVIEW",
                    "overdueNotified", true,
                    "alertType", "REVIEW_OVERDUE"
            )));
            audit.setResultCode(0);
            audit.setOperatorId("SYSTEM");
            audit.setOperatorRole("SYSTEM");
            audit.setTraceId(traceId);
            audit.setClientIp("127.0.0.1");
            audit.setCreatedAt(now);
            auditLogRepository.save(audit);
        } catch (Exception e) {
            throw new IllegalStateException("写入逾期提醒审计日志失败", e);
        }
    }
}
