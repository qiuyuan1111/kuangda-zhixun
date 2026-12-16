package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, Long> {
    List<OutboxEventEntity> findByEventType(String eventType);

    List<OutboxEventEntity> findTop50ByPublishStatusAndNextRetryAtLessThanEqualOrderByIdAsc(
            String publishStatus, Instant now);
}
