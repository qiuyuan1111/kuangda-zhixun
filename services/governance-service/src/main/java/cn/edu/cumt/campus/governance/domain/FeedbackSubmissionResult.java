package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record FeedbackSubmissionResult(String ticketNo, String status, String createdAt) {

    public static FeedbackSubmissionResult pending(String ticketNo, Instant createdAt) {
        return new FeedbackSubmissionResult(ticketNo, "PENDING", java.time.format.DateTimeFormatter.ISO_INSTANT.format(createdAt));
    }
}
