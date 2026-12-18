package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.application.ReviewOverdueReminderService;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BR-A-021 待审公告 60 分钟核验逾期扫描提醒验收测试。
 */
@SpringBootTest
@ActiveProfiles("test")
class ReviewOverdueReminderTest {

    @Autowired private ReviewOverdueReminderService reminderService;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private ResourceAuditLogRepository auditLogRepository;
    @Autowired private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        auditLogRepository.deleteAll();
        noticeRepository.deleteAll();
    }

    @Test
    void shouldNotifyOverduePendingNoticeOnceWithoutBumpingReviewVersion() throws Exception {
        Instant now = Instant.now();

        // 1. 已逾期 PENDING_REVIEW 公告（reviewDueAt = now - 5min）-> 应触发 REVIEW_OVERDUE
        NoticeEntity overdue = buildNotice("NTC-OVERDUE-1", "PENDING_REVIEW", now.minus(5, ChronoUnit.MINUTES));
        noticeRepository.saveAndFlush(overdue);

        // 2. 未逾期 PENDING_REVIEW 公告（reviewDueAt = now + 30min）-> 不得触发
        NoticeEntity fresh = buildNotice("NTC-FRESH-2", "PENDING_REVIEW", now.plus(30, ChronoUnit.MINUTES));
        noticeRepository.saveAndFlush(fresh);

        // 3. 已 PUBLISHED 但 reviewDueAt 已过去 -> 不得触发
        NoticeEntity published = buildNotice("NTC-PUB-3", "PUBLISHED", now.minus(20, ChronoUnit.MINUTES));
        published.setNoticeVersion("NTC-20261217-PUB003");
        noticeRepository.saveAndFlush(published);

        int count = reminderService.scanAndNotifyOverdue();
        assertThat(count).isEqualTo(1);

        // 重复扫描必须幂等防重（返回 0）
        assertThat(reminderService.scanAndNotifyOverdue()).isZero();

        NoticeEntity afterOverdue = noticeRepository.findByNoticeId("NTC-OVERDUE-1").orElseThrow();
        assertThat(afterOverdue.isOverdueNotified()).isTrue();
        assertThat(afterOverdue.getReviewVersion()).isEqualTo(1);

        assertThat(noticeRepository.findByNoticeId("NTC-FRESH-2").orElseThrow().isOverdueNotified()).isFalse();
        assertThat(noticeRepository.findByNoticeId("NTC-PUB-3").orElseThrow().isOverdueNotified()).isFalse();

        List<OutboxEventEntity> healthEvents = outboxEventRepository.findByEventType("health.notice");
        assertThat(healthEvents).hasSize(1);
        JsonNode env = objectMapper.readTree(healthEvents.get(0).getPayloadJson());
        assertThat(env.path("payload").path("healthType").asText()).isEqualTo("REVIEW_OVERDUE");
        assertThat(env.path("payload").path("noticeId").asText()).isEqualTo("NTC-OVERDUE-1");

        List<ResourceAuditLogEntity> audits = auditLogRepository.findAll();
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).getEventCategory()).isEqualTo("HEALTH_ALERT");
        assertThat(audits.get(0).getActionType()).isEqualTo("NOTICE_REVIEW_OVERDUE");
        assertThat(audits.get(0).getNoticeId()).isEqualTo("NTC-OVERDUE-1");
    }

    @Test
    void shouldNotOverwriteReminderFlagWhenDraftIsSavedAfterInterleavedScan() {
        Instant now = Instant.now();
        NoticeEntity overdue = buildNotice("NTC-RACE-1", "PENDING_REVIEW", now.minus(5, ChronoUnit.MINUTES));
        noticeRepository.saveAndFlush(overdue);

        // 事务 A 先读取待审草稿（此时 overdueNotified=false，读取事务结束后实体脱离持久化上下文）
        NoticeEntity draftLoadedBeforeScan = noticeRepository.findByNoticeId("NTC-RACE-1").orElseThrow();
        assertThat(draftLoadedBeforeScan.isOverdueNotified()).isFalse();
        assertThat(draftLoadedBeforeScan.getReviewVersion()).isEqualTo(1);

        // 事务 B 交错执行逾期扫描：原子置 overdue_notified=true，写一条提醒事件与一条审计，且不递增 reviewVersion
        assertThat(reminderService.scanAndNotifyOverdue()).isEqualTo(1);
        NoticeEntity afterScan = noticeRepository.findByNoticeId("NTC-RACE-1").orElseThrow();
        assertThat(afterScan.isOverdueNotified()).isTrue();
        assertThat(afterScan.getReviewVersion()).isEqualTo(1);
        assertThat(outboxEventRepository.findByEventType("health.notice")).hasSize(1);
        assertThat(auditLogRepository.findAll()).hasSize(1);

        // 事务 A 随后保存草稿：内存实体仍带旧标记 false，保存不得把 overdue_notified 回写为 false
        draftLoadedBeforeScan.setReviewRemark("草稿保存与逾期扫描交错");
        draftLoadedBeforeScan.setUpdatedAt(Instant.now());
        noticeRepository.saveAndFlush(draftLoadedBeforeScan);

        NoticeEntity afterDraftSave = noticeRepository.findByNoticeId("NTC-RACE-1").orElseThrow();
        assertThat(afterDraftSave.isOverdueNotified()).isTrue();
        assertThat(afterDraftSave.getReviewVersion()).isEqualTo(2);
        assertThat(afterDraftSave.getReviewRemark()).isEqualTo("草稿保存与逾期扫描交错");

        // 再次扫描不得重复提醒：仍只有 1 条提醒事件与 1 条对应审计
        assertThat(reminderService.scanAndNotifyOverdue()).isZero();
        assertThat(outboxEventRepository.findByEventType("health.notice")).hasSize(1);
        assertThat(auditLogRepository.findAll()).hasSize(1);
    }

    private NoticeEntity buildNotice(String noticeId, String status, Instant reviewDueAt) {
        Instant now = Instant.now();
        NoticeEntity n = new NoticeEntity();
        n.setNoticeId(noticeId);
        n.setTaskId("TASK-" + noticeId);
        n.setRoundId("20261217-1000");
        n.setSourceType("ACADEMIC_EXCEL");
        n.setCampus("南湖校区");
        n.setBuildingId("B2");
        n.setVenueCategory("公用多媒体");
        n.setTargetDate(LocalDate.of(2026, 12, 17));
        n.setPeriodPair("3-4");
        n.setStatus(status);
        n.setCapturedAt(now.minus(70, ChronoUnit.MINUTES));
        n.setValidFrom(now.minus(2, ChronoUnit.HOURS));
        n.setValidTo(now.plus(8, ChronoUnit.HOURS));
        n.setReviewDueAt(reviewDueAt);
        n.setOverdueNotified(false);
        n.setContentSha256("b".repeat(64));
        n.setRuleVersion("RULE-2026-V1.0");
        return n;
    }
}
