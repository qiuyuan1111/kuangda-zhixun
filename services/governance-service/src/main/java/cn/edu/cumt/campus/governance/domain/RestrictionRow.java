package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record RestrictionRow(
        Long id,
        String roomId,
        long layoutVersion,
        String posId,
        boolean restricted,
        int activeCaseCount,
        String reason,
        String lastTicketNo,
        Instant updatedAt,
        long version
) {
}
