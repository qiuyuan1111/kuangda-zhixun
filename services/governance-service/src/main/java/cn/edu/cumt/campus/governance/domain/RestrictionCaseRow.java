package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 座位故障项记录（condition）。
 */
public record RestrictionCaseRow(
        String conditionId,
        String ticketNo,
        String roomId,
        long layoutVersion,
        String posId,
        String faultType,
        String reason,
        boolean restricted,
        String verifierId,
        Instant verifiedAt,
        String repairConfirmedBy,
        Instant repairedAt,
        long version
) {
}
