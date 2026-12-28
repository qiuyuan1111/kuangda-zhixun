package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 楼栋台账表（{@code building}）数据访问接口。
 */
public interface BuildingRepository extends JpaRepository<BuildingEntity, Long> {
    Optional<BuildingEntity> findByBuildingId(String buildingId);
    Optional<BuildingEntity> findByCampusAndAcademicBuildingCode(String campus, String academicBuildingCode);
    List<BuildingEntity> findByBuildingIdIn(List<String> buildingIds);
    List<BuildingEntity> findByEnabledTrue();
}
