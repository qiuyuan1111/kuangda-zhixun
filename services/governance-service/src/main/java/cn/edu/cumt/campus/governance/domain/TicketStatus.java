package cn.edu.cumt.campus.governance.domain;

import java.util.Optional;

public enum TicketStatus {
    PENDING,
    PROCESSING,
    MANUAL_REVIEW,
    REPAIRED,
    CLOSED;

    public static Optional<TicketStatus> fromApi(String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (TicketStatus status : values()) {
            if (status.name().equals(value)) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
