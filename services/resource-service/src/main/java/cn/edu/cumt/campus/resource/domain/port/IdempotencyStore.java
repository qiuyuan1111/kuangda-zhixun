package cn.edu.cumt.campus.resource.domain.port;

import java.util.Optional;

public interface IdempotencyStore {

    <T> Optional<T> findExisting(String callerId, String apiEndpoint, String idempotencyKey,
                                 String requestHash, Class<T> responseType);

    void saveRecord(String callerId, String apiEndpoint, String idempotencyKey,
                    String requestHash, Object responseData);

    String canonicalHash(Object payload);

    /**
     * 校验并归一化请求头 Idempotency-Key：1..128 字符；超过 64 字符时折叠为 64 位 SHA-256 十六进制。
     */
    String normalizeKey(String idempotencyKey);

    /**
     * 为采集任务台账生成全局唯一且不超过 64 字符的 upload_idempotency_key：
     * 对 (调用方, 接口, 归一化幂等键) 做 SHA-256，避免超长与跨调用方同键撞唯一约束。
     */
    String deriveUploadTaskKey(String callerId, String apiEndpoint, String idempotencyKey);
}
