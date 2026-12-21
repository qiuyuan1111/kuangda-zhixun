package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface NoticeScopeStateRepository extends JpaRepository<NoticeScopeStateEntity, Long> {
    Optional<NoticeScopeStateEntity> findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
            String campus, String buildingId, String venueCategory, LocalDate targetDate, String periodPair);

    List<NoticeScopeStateEntity> findByTargetDateAndPeriodPair(LocalDate targetDate, String periodPair);
}
