package cn.edu.cumt.campus.governance.domain.port;

import java.time.Instant;

/**
 * 工单号生成端口。
 */
public interface TicketNumberGenerator {

    /**
     * 基于当前时间生成唯一业务编号。
     *
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    String next(Instant now);
}
