package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record FeedbackTicket(
        String ticketNo,
        String studentId,
        String roomId,
        long layoutVersion,
        String posId,
        ProblemType problemType,
        String description,
        String status,
        Instant observedAt,
        FeedbackSource source,
        Instant createdAt,
        String traceId
) {
}
