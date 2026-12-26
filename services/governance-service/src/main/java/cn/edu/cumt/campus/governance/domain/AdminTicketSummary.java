package cn.edu.cumt.campus.governance.domain;

import java.time.format.DateTimeFormatter;

/**
 * 管理员工单对外摘要视图，映射契约字段并格式化 UTC 时间。
 */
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

    /**
     * 将工单领域对象转换为管理端摘要视图。
     *
     * @param ticket 工单领域记录
     * @return 处理结果或查询结果
     */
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
