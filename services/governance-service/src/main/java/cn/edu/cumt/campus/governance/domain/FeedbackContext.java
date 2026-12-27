package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;
import java.time.LocalDate;

/**
 * D 模块签发的反馈上下文声明，承载用户、教室、位置、观测与时段信息。
 */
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
