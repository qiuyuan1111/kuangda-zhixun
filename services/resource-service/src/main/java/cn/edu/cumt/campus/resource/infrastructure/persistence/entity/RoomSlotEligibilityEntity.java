package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 教室双节段已发布开放资格物化实体（表 {@code room_slot_eligibility}）。
 */
@Entity
@Table(name = "room_slot_eligibility")
public class RoomSlotEligibilityEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "room_id", nullable = false, length = 64)
    private String roomId;

    @Column(name = "target_date", nullable = false)
    private LocalDate targetDate;

    @Column(name = "period_pair", nullable = false, length = 16)
    private String periodPair;

    @Column(name = "listed_available", nullable = false)
    private boolean listedAvailable = false;

    @Column(name = "notice_id", nullable = false, length = 36)
    private String noticeId;

    @Column(name = "notice_version", nullable = false, length = 36)
    private String noticeVersion;

    @Column(name = "source_type", nullable = false, length = 24)
    private String sourceType;

    @Column(name = "captured_at", nullable = false)
    private Instant capturedAt;

    @Column(name = "valid_from", nullable = false)
    private Instant validFrom;

    @Column(name = "valid_to", nullable = false)
    private Instant validTo;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
    public String getPeriodPair() { return periodPair; }
    public void setPeriodPair(String periodPair) { this.periodPair = periodPair; }
    public boolean isListedAvailable() { return listedAvailable; }
    public void setListedAvailable(boolean listedAvailable) { this.listedAvailable = listedAvailable; }
    public String getNoticeId() { return noticeId; }
    public void setNoticeId(String noticeId) { this.noticeId = noticeId; }
    public String getNoticeVersion() { return noticeVersion; }
    public void setNoticeVersion(String noticeVersion) { this.noticeVersion = noticeVersion; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String sourceType) { this.sourceType = sourceType; }
    public Instant getCapturedAt() { return capturedAt; }
    public void setCapturedAt(Instant capturedAt) { this.capturedAt = capturedAt; }
    public Instant getValidFrom() { return validFrom; }
    public void setValidFrom(Instant validFrom) { this.validFrom = validFrom; }
    public Instant getValidTo() { return validTo; }
    public void setValidTo(Instant validTo) { this.validTo = validTo; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
