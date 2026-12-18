package cn.edu.cumt.campus.resource.infrastructure.idempotency;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.IdempotencyRecordEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Optional;

@Service
public class IdempotencyService implements IdempotencyStore {

    private static final int MAX_HEADER_KEY_LENGTH = 128;
    private static final int DB_KEY_COLUMN_LENGTH = 64;

    private final IdempotencyRecordRepository repository;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;

    public IdempotencyService(IdempotencyRecordRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    /**
     * 检查幂等记录：
     * - 校验 Idempotency-Key 必填且长度 1..128；超 64 字符透明折叠为 64 位 SHA-256 十六进制以适配 VARCHAR(64)；
     * - 未命中返回 empty；
     * - 同键同 hash 返回原缓存响应；
     * - 同键异 hash 抛 40901 冲突（SRS §3.2.1 / TC-A-004）。
     */
    @Override
    public <T> Optional<T> findExisting(String callerId, String apiEndpoint, String idempotencyKey,
                                        String requestHash, Class<T> responseType) {
        String storageKey = validateAndNormalizeKey(idempotencyKey);
        Optional<IdempotencyRecordEntity> existing = repository
                .findByCallerIdAndApiEndpointAndIdempotencyKey(callerId, apiEndpoint, storageKey);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        IdempotencyRecordEntity rec = existing.get();
        if (rec.getExpiresAt() != null && rec.getExpiresAt().isBefore(Instant.now())) {
            repository.delete(rec);
            repository.flush();
            return Optional.empty();
        }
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

    @Override
    public void saveRecord(String callerId, String apiEndpoint, String idempotencyKey,
                           String requestHash, Object responseData) {
        String storageKey = validateAndNormalizeKey(idempotencyKey);
        try {
            IdempotencyRecordEntity entity = new IdempotencyRecordEntity();
            entity.setCallerId(callerId);
            entity.setApiEndpoint(apiEndpoint);
            entity.setIdempotencyKey(storageKey);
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

    @Override
    public String canonicalHash(Object payload) {
        try {
            byte[] bytes = canonicalMapper.writeValueAsBytes(payload);
            return sha256Hex(bytes);
        } catch (Exception e) {
            throw new IllegalStateException("计算规范请求摘要失败", e);
        }
    }

    @Override
    public String normalizeKey(String idempotencyKey) {
        return validateAndNormalizeKey(idempotencyKey);
    }

    @Override
    public String deriveUploadTaskKey(String callerId, String apiEndpoint, String idempotencyKey) {
        String normalized = validateAndNormalizeKey(idempotencyKey);
        String material = (callerId == null ? "" : callerId) + "|"
                + (apiEndpoint == null ? "" : apiEndpoint) + "|" + normalized;
        return sha256Hex(material.getBytes(StandardCharsets.UTF_8));
    }

    private static String validateAndNormalizeKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填请求头 Idempotency-Key");
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > MAX_HEADER_KEY_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "Idempotency-Key 长度不能超过 " + MAX_HEADER_KEY_LENGTH + " 字符");
        }
        if (trimmed.length() <= DB_KEY_COLUMN_LENGTH) {
            return trimmed;
        }
        return sha256Hex(trimmed.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
