package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;
import java.time.LocalDate;

public record FeedbackContext(
        String jti,
        String userId,
        String roomId,
        long layoutVersion,
        String posId,
        Instant observedAt,
        FeedbackSource source,
        LocalDate date,
        String slot,
        Instant issuedAt,
        Instant expiresAt
) {
}
