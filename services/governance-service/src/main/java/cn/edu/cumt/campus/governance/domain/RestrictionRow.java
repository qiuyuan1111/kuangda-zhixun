package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 座位限制聚合记录。
 */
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
