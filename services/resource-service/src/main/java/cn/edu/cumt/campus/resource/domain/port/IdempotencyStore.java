package cn.edu.cumt.campus.resource.domain.port;

import java.util.Optional;

/**
 * 写操作幂等存储端口，用于检索、持久化幂等记录与生成规范摘要。
 */
public interface IdempotencyStore {

    /** 按调用方、接口与幂等键检索既有记录；同键异摘要须抛 40901 冲突异常。 */
    <T> Optional<T> findExisting(String callerId, String apiEndpoint, String idempotencyKey,
                                 String requestHash, Class<T> responseType);

    /** 保存写操作成功响应的幂等记录。 */
    void saveRecord(String callerId, String apiEndpoint, String idempotencyKey,
                    String requestHash, Object responseData);

    /** 计算键序无关的请求体规范化 SHA-256 摘要。 */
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
