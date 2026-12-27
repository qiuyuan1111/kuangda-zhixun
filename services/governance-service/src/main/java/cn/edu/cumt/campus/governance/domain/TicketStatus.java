package cn.edu.cumt.campus.governance.domain;

import java.util.Optional;

/**
 * 工单状态枚举，支持按契约值解析。
 */
public enum TicketStatus {
    PENDING,
    PROCESSING,
    MANUAL_REVIEW,
    REPAIRED,
    CLOSED;

    /**
     * 按契约值解析工单状态，非法或空值返回空 Optional。
     *
     * @param value 输入值
     * @return 处理结果或查询结果
     */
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
