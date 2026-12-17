package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.model.agent.AgentAuditRecord;
import cn.edu.cumt.campus.search.domain.port.AgentAuditPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * IF-C-02 Agent 脱敏审计实现（FR-C-009 / TC-C-078）：
 * 当前 search-service 无数据源/迁移（本任务不新增迁移），审计以结构化日志输出脱敏字段
 * （action + reason 原因码 + 匿名会话 + traceId），不记录学生原文与个人信息；
 * 落库 search_audit_log 待后续任务接入（仅在本次任务范围内保持零新增迁移）。
 * 所有字段在写入日志前移除控制字符（CR/LF/TAB、Unicode 行分隔符等），防止日志行伪造。
 */
@Component
public class LoggingAgentAuditPort implements AgentAuditPort {

    private static final Logger log = LoggerFactory.getLogger("campus.search.agent.audit");

    @Override
    public void record(AgentAuditRecord record) {
        if (record == null) {
            return;
        }
        log.warn("agent_audit eventType={} logLevel={} serviceVersion={} traceId={} anonymousSessionId={} action={} reason={} occurredAt={}",
                sanitize(record.eventType()),
                sanitize(record.logLevel()),
                sanitize(record.serviceVersion()),
                sanitize(record.traceId()),
                sanitize(record.anonymousSessionId()),
                sanitize(record.action()),
                sanitize(record.reason()),
                sanitize(record.occurredAt()));
    }

    /**
     * 转义控制字符，保证每个审计字段只能落在同一日志行内。
     */
    static String sanitize(Object value) {
        if (value == null) {
            return "-";
        }
        String raw = String.valueOf(value);
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\r' -> out.append("\\r");
                case '\n' -> out.append("\\n");
                case '\t' -> out.append("\\t");
                default -> {
                    if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
                        out.append("\\u").append(String.format("%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}