package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 公告范围状态锚点表（{@code notice_scope_state}）数据访问接口。
 */
public interface NoticeScopeStateRepository extends JpaRepository<NoticeScopeStateEntity, Long> {
    Optional<NoticeScopeStateEntity> findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
            String campus, String buildingId, String venueCategory, LocalDate targetDate, String periodPair);

    List<NoticeScopeStateEntity> findByTargetDateAndPeriodPair(LocalDate targetDate, String periodPair);

    List<NoticeScopeStateEntity> findByTargetDateAndPeriodPairIn(
            LocalDate targetDate, Collection<String> periodPairs);
}
