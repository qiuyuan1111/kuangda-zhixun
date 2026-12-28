package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 教室台账表（{@code classroom}）数据访问接口。
 */
public interface ClassroomRepository extends JpaRepository<ClassroomEntity, Long> {
    List<ClassroomEntity> findByBuildingId(String buildingId);
    Optional<ClassroomEntity> findByRoomId(String roomId);
    List<ClassroomEntity> findByBuildingIdAndVenueCategory(String buildingId, String venueCategory);
    Optional<ClassroomEntity> findByBuildingIdAndVenueCategoryAndAcademicVenueName(
            String buildingId, String venueCategory, String academicVenueName);
    boolean existsByBuildingIdAndRoomNo(String buildingId, String roomNo);
    List<ClassroomEntity> findByEnabledTrue();
    List<ClassroomEntity> findByBuildingIdAndEnabledTrue(String buildingId);
}
