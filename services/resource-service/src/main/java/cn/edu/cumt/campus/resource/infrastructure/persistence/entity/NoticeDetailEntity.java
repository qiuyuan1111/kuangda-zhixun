package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 公告解析明细行持久化实体（表 {@code notice_detail}），保留原值与校验/修正结果。
 */
@Entity
@Table(name = "notice_detail")
public class NoticeDetailEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "row_id", nullable = false, length = 36)
    private String rowId;

    @Column(name = "notice_id", nullable = false, length = 36)
    private String noticeId;

    @Column(name = "row_no", nullable = false)
    private int rowNo;

    @Column(name = "raw_venue_name", length = 128)
    private String rawVenueName;

    @Column(name = "raw_seat_count_text", length = 64)
    private String rawSeatCountText;

    @Column(name = "draft_venue_name", length = 128)
    private String draftVenueName;

    @Column(name = "matched_room_id", length = 64)
    private String matchedRoomId;

    @Column(name = "academic_seat_count")
    private Integer academicSeatCount;

    @Column(name = "layout_capacity_snapshot")
    private Integer layoutCapacitySnapshot;

    @Column(name = "has_capacity_diff", nullable = false)
    private boolean hasCapacityDiff = false;

    @Column(name = "row_status", nullable = false, length = 16)
    private String rowStatus;

    @Column(name = "error_field", length = 32)
    private String errorField;

    @Column(name = "error_reason", length = 255)
    private String errorReason;

    @Column(name = "corrected_by", length = 64)
    private String correctedBy;

    @Column(name = "corrected_at")
    private Instant correctedAt;

    @Column(name = "correction_reason", length = 255)
    private String correctionReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public String getRowId() { return rowId; }
    public void setRowId(String rowId) { this.rowId = rowId; }
    public String getNoticeId() { return noticeId; }
    public void setNoticeId(String noticeId) { this.noticeId = noticeId; }
    public int getRowNo() { return rowNo; }
    public void setRowNo(int rowNo) { this.rowNo = rowNo; }
    public String getRawVenueName() { return rawVenueName; }
    public void setRawVenueName(String rawVenueName) { this.rawVenueName = rawVenueName; }
    public String getRawSeatCountText() { return rawSeatCountText; }
    public void setRawSeatCountText(String rawSeatCountText) { this.rawSeatCountText = rawSeatCountText; }
    public String getDraftVenueName() { return draftVenueName; }
    public void setDraftVenueName(String draftVenueName) { this.draftVenueName = draftVenueName; }
    public String getMatchedRoomId() { return matchedRoomId; }
    public void setMatchedRoomId(String matchedRoomId) { this.matchedRoomId = matchedRoomId; }
    public Integer getAcademicSeatCount() { return academicSeatCount; }
    public void setAcademicSeatCount(Integer academicSeatCount) { this.academicSeatCount = academicSeatCount; }
    public Integer getLayoutCapacitySnapshot() { return layoutCapacitySnapshot; }
    public void setLayoutCapacitySnapshot(Integer layoutCapacitySnapshot) {
        this.layoutCapacitySnapshot = layoutCapacitySnapshot;
    }
    public boolean isHasCapacityDiff() { return hasCapacityDiff; }
    public void setHasCapacityDiff(boolean hasCapacityDiff) { this.hasCapacityDiff = hasCapacityDiff; }
    public String getRowStatus() { return rowStatus; }
    public void setRowStatus(String rowStatus) { this.rowStatus = rowStatus; }
    public String getErrorField() { return errorField; }
    public void setErrorField(String errorField) { this.errorField = errorField; }
    public String getErrorReason() { return errorReason; }
    public void setErrorReason(String errorReason) { this.errorReason = errorReason; }
    public String getCorrectedBy() { return correctedBy; }
    public void setCorrectedBy(String correctedBy) { this.correctedBy = correctedBy; }
    public Instant getCorrectedAt() { return correctedAt; }
    public void setCorrectedAt(Instant correctedAt) { this.correctedAt = correctedAt; }
    public String getCorrectionReason() { return correctionReason; }
    public void setCorrectionReason(String correctionReason) { this.correctionReason = correctionReason; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
