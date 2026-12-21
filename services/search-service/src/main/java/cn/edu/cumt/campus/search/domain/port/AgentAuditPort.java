package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.agent.AgentAuditRecord;

/**
 * IF-C-02 Agent 脱敏审计端口。
 */
public interface AgentAuditPort {

    void record(AgentAuditRecord record);
}
