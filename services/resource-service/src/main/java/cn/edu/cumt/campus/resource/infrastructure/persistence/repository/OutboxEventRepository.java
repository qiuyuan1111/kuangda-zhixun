package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

/**
 * 事务性发件箱表（{@code outbox_event}）数据访问接口。
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, Long> {
    List<OutboxEventEntity> findByEventType(String eventType);

    List<OutboxEventEntity> findTop20ByPublishStatusAndNextRetryAtLessThanEqualOrderByIdAsc(
            String publishStatus, Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE OutboxEventEntity e SET e.nextRetryAt = :leaseUntil "
            + "WHERE e.id = :id AND e.publishStatus = 'PENDING' "
            + "AND e.nextRetryAt <= :now AND e.nextRetryAt = :expectedNextRetryAt "
            + "AND e.retryCount = :expectedRetryCount")
    int atomicClaim(@Param("id") Long id,
                    @Param("now") Instant now,
                    @Param("expectedNextRetryAt") Instant expectedNextRetryAt,
                    @Param("expectedRetryCount") int expectedRetryCount,
                    @Param("leaseUntil") Instant leaseUntil);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE OutboxEventEntity e SET e.publishStatus = 'SENT', e.publishedAt = :publishedAt, e.lastError = NULL "
            + "WHERE e.id = :id AND e.publishStatus = 'PENDING' "
            + "AND e.nextRetryAt = :claimedLeaseUntil AND e.retryCount = :claimedRetryCount")
    int markSentIfClaimed(@Param("id") Long id,
                          @Param("claimedLeaseUntil") Instant claimedLeaseUntil,
                          @Param("claimedRetryCount") int claimedRetryCount,
                          @Param("publishedAt") Instant publishedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE OutboxEventEntity e SET e.retryCount = :nextRetryCount, e.publishStatus = :nextStatus, "
            + "e.nextRetryAt = :nextRetryAt, e.lastError = :lastError "
            + "WHERE e.id = :id AND e.publishStatus = 'PENDING' "
            + "AND e.nextRetryAt = :claimedLeaseUntil AND e.retryCount = :claimedRetryCount")
    int markFailedIfClaimed(@Param("id") Long id,
                            @Param("claimedLeaseUntil") Instant claimedLeaseUntil,
                            @Param("claimedRetryCount") int claimedRetryCount,
                            @Param("nextRetryCount") int nextRetryCount,
                            @Param("nextStatus") String nextStatus,
                            @Param("nextRetryAt") Instant nextRetryAt,
                            @Param("lastError") String lastError);
}
