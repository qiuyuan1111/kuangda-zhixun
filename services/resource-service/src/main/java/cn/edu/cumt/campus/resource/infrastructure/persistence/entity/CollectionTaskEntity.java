package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import cn.edu.cumt.campus.resource.infrastructure.persistence.type.UnsignedSmallIntJdbcType;
import cn.edu.cumt.campus.resource.infrastructure.persistence.type.UnsignedTinyIntJdbcType;
import org.hibernate.annotations.JdbcType;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 教务采集任务台账持久化实体（表 {@code collection_task}），记录双阶段状态与续传幂等键。
 */
@Entity
@Table(name = "collection_task")
public class CollectionTaskEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "task_id", nullable = false, unique = true, length = 36)
    private String taskId;

    @Column(name = "round_id", nullable = false, length = 32)
    private String roundId;

    @Column(name = "trigger_mode", nullable = false, length = 16)
    private String triggerMode;

    @Column(name = "source_type", nullable = false, length = 24)
    private String sourceType;

    @Column(name = "target_date", nullable = false)
    private LocalDate targetDate;

    @Column(name = "term_code", nullable = false, length = 32)
    private String termCode;

    @JdbcType(UnsignedTinyIntJdbcType.class)
    @Column(name = "academic_week", nullable = false, columnDefinition = "INT")
    private int academicWeek;

    @JdbcType(UnsignedTinyIntJdbcType.class)
    @Column(name = "weekday", nullable = false)
    private int weekday;

    @Column(name = "campus", nullable = false, length = 32)
    private String campus = "南湖校区";

    @Column(name = "building_id", nullable = false, length = 16)
    private String buildingId;

    @Column(name = "venue_category", nullable = false, length = 32)
    private String venueCategory = "公用多媒体";

    @Column(name = "period_pair", nullable = false, length = 16)
    private String periodPair;

    @Column(name = "stage", nullable = false, length = 24)
    private String stage = "REGISTERED";

    @JdbcType(UnsignedTinyIntJdbcType.class)
    @Column(name = "fetch_attempt_count", nullable = false)
    private int fetchAttemptCount = 0;

    @JdbcType(UnsignedSmallIntJdbcType.class)
    @Column(name = "upload_attempt_count", nullable = false)
    private int uploadAttemptCount = 0;

    @Column(name = "expected_row_count")
    private Integer expectedRowCount;

    @Column(name = "actual_row_count")
    private Integer actualRowCount;

    @Column(name = "row_count_verified")
    private Boolean rowCountVerified;

    @Column(name = "captured_at")
    private Instant capturedAt;

    @Column(name = "upload_idempotency_key", unique = true, length = 64)
    private String uploadIdempotencyKey;

    @Column(name = "fallback_handled", nullable = false)
    private boolean fallbackHandled = false;

    @Column(name = "fallback_strategy", nullable = false, length = 24)
    private String fallbackStrategy = "NONE";

    @Column(name = "last_error_code", length = 32)
    private String lastErrorCode;

    @Column(name = "last_error_msg", length = 512)
    private String lastErrorMsg;

    @Column(name = "scheduled_at", nullable = false)
    private Instant scheduledAt = Instant.now();

    @Column(name = "fetch_finished_at")
    private Instant fetchFinishedAt;

    @Column(name = "upload_finished_at")
    private Instant uploadFinishedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 1L;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public String getTaskId() { return taskId; }
    public void setTaskId(String taskId) { this.taskId = taskId; }
    public String getRoundId() { return roundId; }
    public void setRoundId(String roundId) { this.roundId = roundId; }
    public String getTriggerMode() { return triggerMode; }
    public void setTriggerMode(String triggerMode) { this.triggerMode = triggerMode; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
    public String getTermCode() { return termCode; }
    public void setTermCode(String termCode) { this.termCode = termCode; }
    public int getAcademicWeek() { return academicWeek; }
    public void setAcademicWeek(int academicWeek) { this.academicWeek = academicWeek; }
    public int getWeekday() { return weekday; }
    public void setWeekday(int weekday) { this.weekday = weekday; }
    public String getCampus() { return campus; }
    public void setCampus(String campus) { this.campus = campus; }
    public String getBuildingId() { return buildingId; }
    public void setBuildingId(String buildingId) { this.buildingId = buildingId; }
    public String getVenueCategory() { return venueCategory; }
    public void setVenueCategory(String venueCategory) { this.venueCategory = venueCategory; }
    public String getPeriodPair() { return periodPair; }
    public void setPeriodPair(String periodPair) { this.periodPair = periodPair; }
    public String getStage() { return stage; }
    public void setStage(String stage) { this.stage = stage; }
    public int getFetchAttemptCount() { return fetchAttemptCount; }
    public void setFetchAttemptCount(int fetchAttemptCount) { this.fetchAttemptCount = fetchAttemptCount; }
    public int getUploadAttemptCount() { return uploadAttemptCount; }
    public void setUploadAttemptCount(int uploadAttemptCount) { this.uploadAttemptCount = uploadAttemptCount; }
    public Integer getExpectedRowCount() { return expectedRowCount; }
    public void setExpectedRowCount(Integer expectedRowCount) { this.expectedRowCount = expectedRowCount; }
    public Integer getActualRowCount() { return actualRowCount; }
    public void setActualRowCount(Integer actualRowCount) { this.actualRowCount = actualRowCount; }
    public Boolean getRowCountVerified() { return rowCountVerified; }
    public void setRowCountVerified(Boolean rowCountVerified) { this.rowCountVerified = rowCountVerified; }
    public Instant getCapturedAt() { return capturedAt; }
    public void setCapturedAt(Instant capturedAt) { this.capturedAt = capturedAt; }
    public String getUploadIdempotencyKey() { return uploadIdempotencyKey; }
    public void setUploadIdempotencyKey(String uploadIdempotencyKey) {
        this.uploadIdempotencyKey = uploadIdempotencyKey;
    }
    public boolean isFallbackHandled() { return fallbackHandled; }
    public void setFallbackHandled(boolean fallbackHandled) { this.fallbackHandled = fallbackHandled; }
    public String getFallbackStrategy() { return fallbackStrategy; }
    public void setFallbackStrategy(String fallbackStrategy) { this.fallbackStrategy = fallbackStrategy; }
    public String getLastErrorCode() { return lastErrorCode; }
    public void setLastErrorCode(String lastErrorCode) { this.lastErrorCode = lastErrorCode; }
    public String getLastErrorMsg() { return lastErrorMsg; }
    public void setLastErrorMsg(String lastErrorMsg) { this.lastErrorMsg = lastErrorMsg; }
    public Instant getScheduledAt() { return scheduledAt; }
    public void setScheduledAt(Instant scheduledAt) { this.scheduledAt = scheduledAt; }
    public Instant getFetchFinishedAt() { return fetchFinishedAt; }
    public void setFetchFinishedAt(Instant fetchFinishedAt) { this.fetchFinishedAt = fetchFinishedAt; }
    public Instant getUploadFinishedAt() { return uploadFinishedAt; }
    public void setUploadFinishedAt(Instant uploadFinishedAt) { this.uploadFinishedAt = uploadFinishedAt; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
