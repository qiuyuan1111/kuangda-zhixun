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
                record.eventType(),
                record.logLevel(),
                record.serviceVersion(),
                record.traceId(),
                record.anonymousSessionId(),
                record.action(),
                record.reason(),
                record.occurredAt());
    }
}
