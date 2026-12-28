package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 采集任务台账表（{@code collection_task}）数据访问接口。
 */
public interface CollectionTaskRepository extends JpaRepository<CollectionTaskEntity, Long> {
    Optional<CollectionTaskEntity> findByTaskId(String taskId);
    Optional<CollectionTaskEntity> findByUploadIdempotencyKey(String uploadIdempotencyKey);
    List<CollectionTaskEntity> findByStageIn(List<String> stages);
    Page<CollectionTaskEntity> findByRoundId(String roundId, Pageable pageable);
    Page<CollectionTaskEntity> findByTargetDate(LocalDate targetDate, Pageable pageable);
    Page<CollectionTaskEntity> findByStage(String stage, Pageable pageable);
    List<CollectionTaskEntity> findAllByTargetDate(LocalDate targetDate);
    List<CollectionTaskEntity> findAllByTargetDateGreaterThanEqualAndTargetDateLessThanEqual(
            LocalDate from, LocalDate to);
    List<CollectionTaskEntity> findAllByTargetDateGreaterThanEqual(LocalDate from);
    List<CollectionTaskEntity> findAllByTargetDateLessThanEqual(LocalDate to);
    List<CollectionTaskEntity> findByBuildingIdInAndStageIn(
            Collection<String> buildingIds, Collection<String> stages);
}
