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
 * 公告错误人工移交与签收回执实体（表 {@code notice_error_handover}）。
 */
@Entity
@Table(name = "notice_error_handover")
public class NoticeErrorHandoverEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "handover_id", nullable = false, unique = true, length = 36)
    private String handoverId;

    @Column(name = "ticket_no", nullable = false, unique = true, length = 64)
    private String ticketNo;

    @Column(name = "room_id", nullable = false, length = 64)
    private String roomId;

    @Column(name = "target_date", nullable = false)
    private LocalDate targetDate;

    @Column(name = "period_pair", nullable = false, length = 16)
    private String periodPair;

    @Column(name = "orig_notice_version", length = 36)
    private String origNoticeVersion;

    @Column(name = "expected_ticket_version", nullable = false)
    private Long expectedTicketVersion = 1L;

    @Column(name = "evidence_summary", nullable = false, length = 1024)
    private String evidenceSummary;

    @Column(name = "handed_over_by", nullable = false, length = 64)
    private String handedOverBy;

    @Column(name = "handed_over_at", nullable = false)
    private Instant handedOverAt;

    @Column(name = "status", nullable = false, length = 24)
    private String status = "RECEIVED";

    @Column(name = "receiver_id", length = 64)
    private String receiverId;

    @Column(name = "received_at")
    private Instant receivedAt;

    @Column(name = "corrected_notice_version", length = 36)
    private String correctedNoticeVersion;

    @Column(name = "resolution_conclusion", length = 1024)
    private String resolutionConclusion;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 1L;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public String getHandoverId() { return handoverId; }
    public void setHandoverId(String handoverId) { this.handoverId = handoverId; }
    public String getTicketNo() { return ticketNo; }
    public void setTicketNo(String ticketNo) { this.ticketNo = ticketNo; }
    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
    public String getPeriodPair() { return periodPair; }
    public void setPeriodPair(String periodPair) { this.periodPair = periodPair; }
    public String getOrigNoticeVersion() { return origNoticeVersion; }
    public void setOrigNoticeVersion(String origNoticeVersion) { this.origNoticeVersion = origNoticeVersion; }
    public Long getExpectedTicketVersion() { return expectedTicketVersion; }
    public void setExpectedTicketVersion(Long expectedTicketVersion) {
        this.expectedTicketVersion = expectedTicketVersion;
    }
    public String getEvidenceSummary() { return evidenceSummary; }
    public void setEvidenceSummary(String evidenceSummary) { this.evidenceSummary = evidenceSummary; }
    public String getHandedOverBy() { return handedOverBy; }
    public void setHandedOverBy(String handedOverBy) { this.handedOverBy = handedOverBy; }
    public Instant getHandedOverAt() { return handedOverAt; }
    public void setHandedOverAt(Instant handedOverAt) { this.handedOverAt = handedOverAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getReceiverId() { return receiverId; }
    public void setReceiverId(String receiverId) { this.receiverId = receiverId; }
    public Instant getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Instant receivedAt) { this.receivedAt = receivedAt; }
    public String getCorrectedNoticeVersion() { return correctedNoticeVersion; }
    public void setCorrectedNoticeVersion(String correctedNoticeVersion) {
        this.correctedNoticeVersion = correctedNoticeVersion;
    }
    public String getResolutionConclusion() { return resolutionConclusion; }
    public void setResolutionConclusion(String resolutionConclusion) {
        this.resolutionConclusion = resolutionConclusion;
    }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
