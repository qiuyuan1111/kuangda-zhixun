package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "seat_position")
public class SeatPositionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "room_id", nullable = false, length = 64)
    private String roomId;

    @Column(name = "layout_version", nullable = false)
    private Integer layoutVersion;

    @Column(name = "pos_id", nullable = false, length = 64)
    private String posId;

    @Column(name = "row_no", nullable = false)
    private short rowNo;

    @Column(name = "col_no", nullable = false)
    private short colNo;

    @Column(name = "coord_x", nullable = false, precision = 8, scale = 4)
    private BigDecimal coordX;

    @Column(name = "coord_y", nullable = false, precision = 8, scale = 4)
    private BigDecimal coordY;

    @Column(name = "prev_pos_id", length = 64)
    private String prevPosId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public Long getId() { return id; }
    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }
    public Integer getLayoutVersion() { return layoutVersion; }
    public void setLayoutVersion(Integer layoutVersion) { this.layoutVersion = layoutVersion; }
    public String getPosId() { return posId; }
    public void setPosId(String posId) { this.posId = posId; }
    public short getRowNo() { return rowNo; }
    public void setRowNo(short rowNo) { this.rowNo = rowNo; }
    public short getColNo() { return colNo; }
    public void setColNo(short colNo) { this.colNo = colNo; }
    public BigDecimal getCoordX() { return coordX; }
    public void setCoordX(BigDecimal coordX) { this.coordX = coordX; }
    public BigDecimal getCoordY() { return coordY; }
    public void setCoordY(BigDecimal coordY) { this.coordY = coordY; }
    public String getPrevPosId() { return prevPosId; }
    public void setPrevPosId(String prevPosId) { this.prevPosId = prevPosId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
