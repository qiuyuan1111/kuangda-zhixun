package cn.edu.cumt.campus.governance.domain;

import java.time.format.DateTimeFormatter;

public record AdminTicketSummary(
        String ticketNo,
        String status,
        String type,
        String description,
        String roomId,
        String posId,
        long layoutVersion,
        long version,
        String createdAt,
        String observedAt,
        String source
) {

    public static AdminTicketSummary from(AdminTicket ticket) {
        return new AdminTicketSummary(
                ticket.ticketNo(),
                ticket.status(),
                ticket.problemType(),
                ticket.description(),
                ticket.roomId(),
                ticket.posId(),
                ticket.layoutVersion(),
                ticket.version(),
                format(ticket.createdAt()),
                format(ticket.observedAt()),
                ticket.source());
    }

    private static String format(java.time.Instant instant) {
        return instant == null ? null : DateTimeFormatter.ISO_INSTANT.format(instant);
    }
}
