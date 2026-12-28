package cn.edu.cumt.campus.governance.domain;

/**
 * 已落库的幂等记录。
 */
public record StoredIdempotency(String requestHash, String responseJson) {
}
