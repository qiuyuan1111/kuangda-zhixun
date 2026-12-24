package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 空闲教室公告主表持久化实体（表 {@code notice}），管理草稿核验与发布生命周期。
 */
@Entity
@Table(name = "notice")
public class NoticeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "notice_id", nullable = false, unique = true, length = 36)
    private String noticeId;

    @Column(name = "notice_version", unique = true, length = 36)
    private String noticeVersion;

    @Column(name = "task_id", nullable = false, length = 36)
    private String taskId;

    @Column(name = "round_id", nullable = false, length = 32)
    private String roundId;

    @Column(name = "source_type", nullable = false, length = 24)
    private String sourceType;

    @Column(name = "campus", nullable = false, length = 32)
    private String campus = "南湖校区";

    @Column(name = "building_id", nullable = false, length = 16)
    private String buildingId;

    @Column(name = "venue_category", nullable = false, length = 32)
    private String venueCategory = "公用多媒体";

    @Column(name = "target_date", nullable = false)
    private LocalDate targetDate;

    @Column(name = "period_pair", nullable = false, length = 16)
    private String periodPair;

    @Column(name = "status", nullable = false, length = 24)
    private String status = "PENDING_REVIEW";

    @Version
    @Column(name = "review_version", nullable = false)
    private int reviewVersion = 1;

    @Column(name = "compared_notice_version", length = 36)
    private String comparedNoticeVersion;

    @Column(name = "base_version", length = 36)
    private String baseVersion;

    @Column(name = "is_zero_empty_list", nullable = false)
    private boolean zeroEmptyList = false;

    @Column(name = "total_row_count", nullable = false)
    private int totalRowCount = 0;

    @Column(name = "unresolved_error_count", nullable = false)
    private int unresolvedErrorCount = 0;

    @Column(name = "capacity_diff_count", nullable = false)
    private int capacityDiffCount = 0;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "diff_summary_json")
    private String diffSummaryJson;

    @Column(name = "captured_at", nullable = false)
    private Instant capturedAt;

    @Column(name = "valid_from", nullable = false)
    private Instant validFrom;

    @Column(name = "valid_to", nullable = false)
    private Instant validTo;

    @Column(name = "review_due_at", nullable = false)
    private Instant reviewDueAt;

    // BR-A-021：overdue_notified 仅由 NoticeRepository.markOverdueNotifiedIfPending 专用条件更新维护，
    // 不参与实体整行更新，避免扫描已置 true 后被并发加载的旧草稿实体覆盖回 false。
    @Column(name = "overdue_notified", nullable = false, updatable = false)
    private boolean overdueNotified = false;

    @Column(name = "reviewed_by", length = 64)
    private String reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "review_remark", length = 512)
    private String reviewRemark;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "content_sha256", nullable = false, length = 64)
    private String contentSha256;

    @Column(name = "rule_version", nullable = false, length = 24)
    private String ruleVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public String getNoticeId() { return noticeId; }
    public void setNoticeId(String noticeId) { this.noticeId = noticeId; }
    public String getNoticeVersion() { return noticeVersion; }
    public void setNoticeVersion(String noticeVersion) { this.noticeVersion = noticeVersion; }
    public String getTaskId() { return taskId; }
    public void setTaskId(String taskId) { this.taskId = taskId; }
    public String getRoundId() { return roundId; }
    public void setRoundId(String roundId) { this.roundId = roundId; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public String getCampus() { return campus; }
    public void setCampus(String campus) { this.campus = campus; }
    public String getBuildingId() { return buildingId; }
    public void setBuildingId(String buildingId) { this.buildingId = buildingId; }
    public String getVenueCategory() { return venueCategory; }
    public void setVenueCategory(String venueCategory) { this.venueCategory = venueCategory; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
    public String getPeriodPair() { return periodPair; }
    public void setPeriodPair(String periodPair) { this.periodPair = periodPair; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public int getReviewVersion() { return reviewVersion; }
    public void setReviewVersion(int reviewVersion) { this.reviewVersion = reviewVersion; }
    public String getComparedNoticeVersion() { return comparedNoticeVersion; }
    public void setComparedNoticeVersion(String comparedNoticeVersion) {
        this.comparedNoticeVersion = comparedNoticeVersion;
    }
    public String getBaseVersion() { return baseVersion; }
    public void setBaseVersion(String baseVersion) { this.baseVersion = baseVersion; }
    public boolean isZeroEmptyList() { return zeroEmptyList; }
    public void setZeroEmptyList(boolean zeroEmptyList) { this.zeroEmptyList = zeroEmptyList; }
    public int getTotalRowCount() { return totalRowCount; }
    public void setTotalRowCount(int totalRowCount) { this.totalRowCount = totalRowCount; }
    public int getUnresolvedErrorCount() { return unresolvedErrorCount; }
    public void setUnresolvedErrorCount(int unresolvedErrorCount) { this.unresolvedErrorCount = unresolvedErrorCount; }
    public int getCapacityDiffCount() { return capacityDiffCount; }
    public void setCapacityDiffCount(int capacityDiffCount) { this.capacityDiffCount = capacityDiffCount; }
    public String getDiffSummaryJson() { return diffSummaryJson; }
    public void setDiffSummaryJson(String diffSummaryJson) { this.diffSummaryJson = diffSummaryJson; }
    public Instant getCapturedAt() { return capturedAt; }
    public void setCapturedAt(Instant capturedAt) { this.capturedAt = capturedAt; }
    public Instant getValidFrom() { return validFrom; }
    public void setValidFrom(Instant validFrom) { this.validFrom = validFrom; }
    public Instant getValidTo() { return validTo; }
    public void setValidTo(Instant validTo) { this.validTo = validTo; }
    public Instant getReviewDueAt() { return reviewDueAt; }
    public void setReviewDueAt(Instant reviewDueAt) { this.reviewDueAt = reviewDueAt; }
    public boolean isOverdueNotified() { return overdueNotified; }
    public void setOverdueNotified(boolean overdueNotified) { this.overdueNotified = overdueNotified; }
    public String getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(String reviewedBy) { this.reviewedBy = reviewedBy; }
    public Instant getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(Instant reviewedAt) { this.reviewedAt = reviewedAt; }
    public String getReviewRemark() { return reviewRemark; }
    public void setReviewRemark(String reviewRemark) { this.reviewRemark = reviewRemark; }
    public String getContentSha256() { return contentSha256; }
    public void setContentSha256(String contentSha256) { this.contentSha256 = contentSha256; }
    public String getRuleVersion() { return ruleVersion; }
    public void setRuleVersion(String ruleVersion) { this.ruleVersion = ruleVersion; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
