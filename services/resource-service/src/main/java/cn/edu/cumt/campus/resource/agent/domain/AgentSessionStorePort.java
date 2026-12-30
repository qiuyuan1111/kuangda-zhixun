package cn.edu.cumt.campus.resource.agent.domain;

import java.util.List;
import java.util.Optional;

/**
 * 智能体会话与决策记忆仓储端口（Repository + 依赖倒置原则）。
 */
public interface AgentSessionStorePort {

    void save(AgentModels.AgentSessionRecord session);

    Optional<AgentModels.AgentSessionRecord> findById(String sessionId);

    List<AgentModels.AgentSessionRecord> listRecent(int limit);
}
