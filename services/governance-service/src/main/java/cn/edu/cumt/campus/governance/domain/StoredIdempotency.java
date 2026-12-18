package cn.edu.cumt.campus.governance.domain;

public record StoredIdempotency(String requestHash, String responseJson) {
}
