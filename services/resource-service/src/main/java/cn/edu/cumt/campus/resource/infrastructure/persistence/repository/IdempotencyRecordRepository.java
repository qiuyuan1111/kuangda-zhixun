package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.IdempotencyRecordEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 写操作幂等记录表（{@code idempotency_record}）数据访问接口。
 */
public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecordEntity, Long> {
    Optional<IdempotencyRecordEntity> findByCallerIdAndApiEndpointAndIdempotencyKey(
            String callerId, String apiEndpoint, String idempotencyKey);
}
