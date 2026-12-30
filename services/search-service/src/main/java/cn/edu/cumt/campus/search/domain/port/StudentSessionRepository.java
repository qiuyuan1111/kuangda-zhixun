package cn.edu.cumt.campus.search.domain.port;

import java.time.Instant;
import java.util.Optional;

public interface StudentSessionRepository {

    void insert(String tokenHash, String userId, Instant createdAt, Instant expiresAt);

    Optional<String> findActiveUserId(String tokenHash, Instant now);

    void touch(String tokenHash, Instant now);

    void revoke(String tokenHash, Instant revokedAt);
}