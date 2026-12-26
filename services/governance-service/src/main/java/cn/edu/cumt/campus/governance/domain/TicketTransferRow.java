package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 公告错误人工移交记录。
 */
public record TicketTransferRow(
        Long transferId,
        String ticketNo,
        String roomId,
        LocalDate targetDate,
        String slot,
        String noticeVersion,
        String transferReason,
        String senderId,
        String receiverId,
        String transferStatus,
        Instant transferredAt,
        Instant receivedAt,
        String result,
        String newNoticeVersion,
        Instant completedAt,
        long version,
        long expectedTicketVersion
) {
}
