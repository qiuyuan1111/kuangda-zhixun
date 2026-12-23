package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import cn.edu.cumt.campus.resource.infrastructure.persistence.type.UnsignedTinyIntJdbcType;
import org.hibernate.annotations.JdbcType;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 校历映射持久化实体（表 {@code academic_calendar}），支撑教学周与采集开关解析。
 */
@Entity
@Table(name = "academic_calendar")
public class AcademicCalendarEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "calendar_date", nullable = false, unique = true)
    private LocalDate calendarDate;

    @Column(name = "term_code", nullable = false, length = 32)
    private String termCode;

    @JdbcType(UnsignedTinyIntJdbcType.class)
    @Column(name = "academic_week", nullable = false, columnDefinition = "INT")
    private int academicWeek;

    @JdbcType(UnsignedTinyIntJdbcType.class)
    @Column(name = "weekday", nullable = false)
    private int weekday;

    @Column(name = "day_type", nullable = false, length = 16)
    private String dayType = "TEACHING_DAY";

    @Column(name = "collection_enabled", nullable = false)
    private boolean collectionEnabled = true;

    @Column(name = "remark", length = 128)
    private String remark;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Long getId() { return id; }
    public LocalDate getCalendarDate() { return calendarDate; }
    public void setCalendarDate(LocalDate calendarDate) { this.calendarDate = calendarDate; }
    public String getTermCode() { return termCode; }
    public void setTermCode(String termCode) { this.termCode = termCode; }
    public int getAcademicWeek() { return academicWeek; }
    public void setAcademicWeek(int academicWeek) { this.academicWeek = academicWeek; }
    public int getWeekday() { return weekday; }
    public void setWeekday(int weekday) { this.weekday = weekday; }
    public String getDayType() { return dayType; }
    public void setDayType(String dayType) { this.dayType = dayType; }
    public boolean isCollectionEnabled() { return collectionEnabled; }
    public void setCollectionEnabled(boolean collectionEnabled) { this.collectionEnabled = collectionEnabled; }
    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
