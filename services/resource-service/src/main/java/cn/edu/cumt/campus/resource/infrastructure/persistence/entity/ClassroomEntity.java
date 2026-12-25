package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/**
 * 教室基础台账持久化实体（表 {@code classroom}），维护楼层、房间号、教务场地名与临关状态。
 */
@Entity
@Table(name = "classroom")
public class ClassroomEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "room_id", nullable = false, unique = true, length = 64)
    private String roomId;

    @Column(name = "building_id", nullable = false, length = 16)
    private String buildingId;

    @Column(name = "floor_no", nullable = false)
    private short floorNo;

    @Column(name = "room_no", nullable = false, length = 32)
    private String roomNo;

    @Column(name = "academic_venue_name", nullable = false, length = 64)
    private String academicVenueName;

    @Column(name = "venue_category", nullable = false, length = 32)
    private String venueCategory = "公用多媒体";

    @Column(name = "current_layout_version")
    private Integer currentLayoutVersion;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Column(name = "temporarily_closed", nullable = false)
    private boolean temporarilyClosed = false;

    @Column(name = "close_reason", length = 255)
    private String closeReason;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 1L;

    @Column(name = "effective_at", nullable = false)
    private Instant effectiveAt = Instant.now();

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }
    public String getBuildingId() { return buildingId; }
    public void setBuildingId(String buildingId) { this.buildingId = buildingId; }
    public short getFloorNo() { return floorNo; }
    public void setFloorNo(short floorNo) { this.floorNo = floorNo; }
    public String getRoomNo() { return roomNo; }
    public void setRoomNo(String roomNo) { this.roomNo = roomNo; }
    public String getAcademicVenueName() { return academicVenueName; }
    public void setAcademicVenueName(String academicVenueName) { this.academicVenueName = academicVenueName; }
    public String getVenueCategory() { return venueCategory; }
    public void setVenueCategory(String venueCategory) { this.venueCategory = venueCategory; }
    public Integer getCurrentLayoutVersion() { return currentLayoutVersion; }
    public void setCurrentLayoutVersion(Integer currentLayoutVersion) {
        this.currentLayoutVersion = currentLayoutVersion;
    }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isTemporarilyClosed() { return temporarilyClosed; }
    public void setTemporarilyClosed(boolean temporarilyClosed) { this.temporarilyClosed = temporarilyClosed; }
    public String getCloseReason() { return closeReason; }
    public void setCloseReason(String closeReason) { this.closeReason = closeReason; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public Instant getEffectiveAt() { return effectiveAt; }
    public void setEffectiveAt(Instant effectiveAt) { this.effectiveAt = effectiveAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
