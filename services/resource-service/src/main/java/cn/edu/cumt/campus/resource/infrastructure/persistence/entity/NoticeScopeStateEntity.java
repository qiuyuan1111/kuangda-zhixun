package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 公告范围现行状态与并发锁锚点实体（表 {@code notice_scope_state}）。
 */
@Entity
@Table(name = "notice_scope_state")
public class NoticeScopeStateEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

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

    @Column(name = "active_notice_id", length = 36)
    private String activeNoticeId;

    @Column(name = "active_notice_version", length = 36)
    private String activeNoticeVersion;

    @Column(name = "active_source_type", length = 24)
    private String activeSourceType;

    @Column(name = "active_is_zero_empty", nullable = false)
    private boolean activeIsZeroEmpty = false;

    @Column(name = "active_captured_at")
    private Instant activeCapturedAt;

    @Column(name = "active_valid_from")
    private Instant activeValidFrom;

    @Column(name = "active_valid_to")
    private Instant activeValidTo;

    @Column(name = "source_status", nullable = false, length = 24)
    private String sourceStatus = "NO_DATA";

    @Column(name = "last_failed_task_id", length = 36)
    private String lastFailedTaskId;

    @Column(name = "last_failed_at")
    private Instant lastFailedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 1L;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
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
    public String getActiveNoticeId() { return activeNoticeId; }
    public void setActiveNoticeId(String activeNoticeId) { this.activeNoticeId = activeNoticeId; }
    public String getActiveNoticeVersion() { return activeNoticeVersion; }
    public void setActiveNoticeVersion(String activeNoticeVersion) { this.activeNoticeVersion = activeNoticeVersion; }
    public String getActiveSourceType() { return activeSourceType; }
    public void setActiveSourceType(String activeSourceType) { this.activeSourceType = activeSourceType; }
    public boolean isActiveIsZeroEmpty() { return activeIsZeroEmpty; }
    public void setActiveIsZeroEmpty(boolean activeIsZeroEmpty) { this.activeIsZeroEmpty = activeIsZeroEmpty; }
    public Instant getActiveCapturedAt() { return activeCapturedAt; }
    public void setActiveCapturedAt(Instant activeCapturedAt) { this.activeCapturedAt = activeCapturedAt; }
    public Instant getActiveValidFrom() { return activeValidFrom; }
    public void setActiveValidFrom(Instant activeValidFrom) { this.activeValidFrom = activeValidFrom; }
    public Instant getActiveValidTo() { return activeValidTo; }
    public void setActiveValidTo(Instant activeValidTo) { this.activeValidTo = activeValidTo; }
    public String getSourceStatus() { return sourceStatus; }
    public void setSourceStatus(String sourceStatus) { this.sourceStatus = sourceStatus; }
    public String getLastFailedTaskId() { return lastFailedTaskId; }
    public void setLastFailedTaskId(String lastFailedTaskId) { this.lastFailedTaskId = lastFailedTaskId; }
    public Instant getLastFailedAt() { return lastFailedAt; }
    public void setLastFailedAt(Instant lastFailedAt) { this.lastFailedAt = lastFailedAt; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
