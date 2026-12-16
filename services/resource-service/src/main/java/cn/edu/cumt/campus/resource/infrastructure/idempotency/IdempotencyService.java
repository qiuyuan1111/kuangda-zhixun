package cn.edu.cumt.campus.resource.infrastructure.idempotency;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.IdempotencyRecordEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

@Service
public class IdempotencyService implements IdempotencyStore {

    private final IdempotencyRecordRepository repository;
    private final ObjectMapper objectMapper;

    public IdempotencyService(IdempotencyRecordRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /**
     * 检查幂等记录：
     * - 未命中返回 empty；
     * - 同键同 hash 返回原缓存响应；
     * - 同键异 hash 抛 40901 冲突（SRS §3.2.1 / TC-A-004）。
     */
    public <T> Optional<T> findExisting(String callerId, String apiEndpoint, String idempotencyKey,
                                        String requestHash, Class<T> responseType) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        Optional<IdempotencyRecordEntity> existing = repository
                .findByCallerIdAndApiEndpointAndIdempotencyKey(callerId, apiEndpoint, idempotencyKey);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        IdempotencyRecordEntity rec = existing.get();
        if (!rec.getRequestHash().equals(requestHash)) {
            throw new BizException(ErrorCode.CONFLICT,
                    "同一 Idempotency-Key 被用于不同请求内容，拒绝覆盖（40901）");
        }
        try {
            return Optional.of(objectMapper.readValue(rec.getResponseBodyJson(), responseType));
        } catch (Exception e) {
            throw new IllegalStateException("反序列化幂等响应缓存失败", e);
        }
    }

    public void saveRecord(String callerId, String apiEndpoint, String idempotencyKey,
                           String requestHash, Object responseData) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return;
        }
        try {
            IdempotencyRecordEntity entity = new IdempotencyRecordEntity();
            entity.setCallerId(callerId);
            entity.setApiEndpoint(apiEndpoint);
            entity.setIdempotencyKey(idempotencyKey);
            entity.setRequestHash(requestHash);
            entity.setHttpStatus(200);
            entity.setResponseCode(0);
            entity.setResponseBodyJson(objectMapper.writeValueAsString(responseData));
            entity.setExpiresAt(Instant.now().plus(7, ChronoUnit.DAYS));
            repository.save(entity);
        } catch (Exception e) {
            throw new IllegalStateException("写入幂等记录失败", e);
        }
    }
}
