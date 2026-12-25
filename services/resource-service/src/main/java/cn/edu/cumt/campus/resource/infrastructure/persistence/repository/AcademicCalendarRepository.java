package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

/**
 * 校历映射表（{@code academic_calendar}）数据访问接口。
 */
public interface AcademicCalendarRepository extends JpaRepository<AcademicCalendarEntity, Long> {
    Optional<AcademicCalendarEntity> findByCalendarDate(LocalDate calendarDate);
}
