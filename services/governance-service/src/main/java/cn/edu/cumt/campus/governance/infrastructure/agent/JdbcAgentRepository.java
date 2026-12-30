package cn.edu.cumt.campus.governance.infrastructure.agent;

import cn.edu.cumt.campus.governance.domain.AgentActionProposal;
import cn.edu.cumt.campus.governance.domain.AgentMessageRecord;
import cn.edu.cumt.campus.governance.domain.AgentSessionRecord;
import cn.edu.cumt.campus.governance.domain.AgentToolCallRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * 治理效能 Agent 会话、消息、工具调用、动作提案与审计的 JDBC 持久化实现。
 */
@Repository
public class JdbcAgentRepository {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcAgentRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public JdbcAgentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 新建会话。
     *
     * @param sessionId  会话编号
     * @param operatorId 管理员标识
     * @param now        当前时间
     */
    public void insertSession(String sessionId, String operatorId, Instant now) {
        jdbcTemplate.update(
                "INSERT INTO agent_session (session_id, operator_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                sessionId, operatorId, toUtcDateTime(now), toUtcDateTime(now));
    }

    /**
     * 查询会话。
     *
     * @param sessionId 会话编号
     * @return 会话记录
     */
    public Optional<AgentSessionRecord> findSession(String sessionId) {
        List<AgentSessionRecord> rows = jdbcTemplate.query(
                "SELECT session_id, operator_id, created_at, updated_at FROM agent_session WHERE session_id = ?",
                (rs, rowNum) -> new AgentSessionRecord(
                        rs.getString("session_id"),
                        rs.getString("operator_id"),
                        fromUtcDateTime(rs.getTimestamp("created_at")),
                        fromUtcDateTime(rs.getTimestamp("updated_at"))),
                sessionId);
        return rows.stream().findFirst();
    }

    /**
     * 更新会话更新时间。
     *
     * @param sessionId 会话编号
     * @param now       当前时间
     */
    public void touchSession(String sessionId, Instant now) {
        jdbcTemplate.update("UPDATE agent_session SET updated_at = ? WHERE session_id = ?",
                toUtcDateTime(now), sessionId);
    }

    /**
     * 写入消息记录。
     *
     * @param sessionId 会话编号
     * @param role      角色（USER/ASSISTANT）
     * @param content   消息内容
     * @param intent    解析意图
     * @param degraded  是否降级
     * @param now       当前时间
     * @return 消息主键
     */
    public long insertMessage(String sessionId, String role, String content, String intent,
                              boolean degraded, Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO agent_message (session_id, role, content, intent, degraded, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, sessionId);
            ps.setString(2, role);
            ps.setString(3, content);
            if (intent == null) {
                ps.setNull(4, Types.VARCHAR);
            } else {
                ps.setString(4, intent);
            }
            ps.setBoolean(5, degraded);
            ps.setTimestamp(6, Timestamp.valueOf(toUtcDateTime(now)));
            return ps;
        }, keys);
        Number key = keys.getKey();
        return key == null ? 0L : key.longValue();
    }

    /**
     * 查询会话消息。
     *
     * @param sessionId 会话编号
     * @return 消息列表
     */
    public List<AgentMessageRecord> listMessages(String sessionId) {
        return jdbcTemplate.query(
                "SELECT message_id, session_id, role, content, intent, degraded, created_at "
                        + "FROM agent_message WHERE session_id = ? ORDER BY message_id ASC",
                (rs, rowNum) -> new AgentMessageRecord(
                        rs.getLong("message_id"),
                        rs.getString("session_id"),
                        rs.getString("role"),
                        rs.getString("content"),
                        rs.getString("intent"),
                        rs.getBoolean("degraded"),
                        fromUtcDateTime(rs.getTimestamp("created_at"))),
                sessionId);
    }

    /**
     * 写入工具调用审计。
     *
     * @param sessionId     会话编号
     * @param toolName      工具名
     * @param paramsJson    参数 JSON
     * @param resultSummary 结果摘要
     * @param status        状态（SUCCESS/FAILED）
     * @param durationMs    耗时毫秒
     * @param now           当前时间
     */
    public void insertToolCall(String sessionId, String toolName, String paramsJson, String resultSummary,
                               String status, long durationMs, Instant now) {
        jdbcTemplate.update(
                "INSERT INTO agent_tool_call (session_id, tool_name, params_json, result_summary, status, "
                        + "duration_ms, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                sessionId, toolName, paramsJson, resultSummary, status, durationMs, toUtcDateTime(now));
    }

    /**
     * 查询会话工具调用记录。
     *
     * @param sessionId 会话编号
     * @return 工具调用列表
     */
    public List<AgentToolCallRecord> listToolCalls(String sessionId) {
        return jdbcTemplate.query(
                "SELECT call_id, session_id, tool_name, params_json, result_summary, status, duration_ms, "
                        + "created_at FROM agent_tool_call WHERE session_id = ? ORDER BY call_id ASC",
                (rs, rowNum) -> new AgentToolCallRecord(
                        rs.getLong("call_id"),
                        rs.getString("session_id"),
                        rs.getString("tool_name"),
                        rs.getString("params_json"),
                        rs.getString("result_summary"),
                        rs.getString("status"),
                        rs.getLong("duration_ms"),
                        fromUtcDateTime(rs.getTimestamp("created_at"))),
                sessionId);
    }

    /**
     * 写入动作提案。
     *
     * @param proposal 提案
     */
    public void insertProposal(AgentActionProposal proposal) {
        jdbcTemplate.update(
                "INSERT INTO agent_action_proposal (proposal_id, session_id, operator_id, action, target_ref, "
                        + "params_json, reason, risk_note, status, expires_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                proposal.proposalId(), proposal.sessionId(), proposal.operatorId(), proposal.action(),
                proposal.targetRef(), proposal.paramsJson(), proposal.reason(), proposal.riskNote(),
                proposal.status(), toUtcDateTime(proposal.expiresAt()), toUtcDateTime(proposal.createdAt()));
    }

    /**
     * 查询动作提案。
     *
     * @param proposalId 提案编号
     * @return 提案
     */
    public Optional<AgentActionProposal> findProposal(String proposalId) {
        List<AgentActionProposal> rows = jdbcTemplate.query(
                "SELECT proposal_id, session_id, operator_id, action, target_ref, params_json, reason, risk_note, "
                        + "status, expires_at, created_at, decided_at, decided_by, result_json "
                        + "FROM agent_action_proposal WHERE proposal_id = ?",
                (rs, rowNum) -> new AgentActionProposal(
                        rs.getString("proposal_id"),
                        rs.getString("session_id"),
                        rs.getString("operator_id"),
                        rs.getString("action"),
                        rs.getString("target_ref"),
                        rs.getString("params_json"),
                        rs.getString("reason"),
                        rs.getString("risk_note"),
                        rs.getString("status"),
                        fromUtcDateTime(rs.getTimestamp("expires_at")),
                        fromUtcDateTime(rs.getTimestamp("created_at")),
                        fromUtcDateTime(rs.getTimestamp("decided_at")),
                        rs.getString("decided_by"),
                        rs.getString("result_json")),
                proposalId);
        return rows.stream().findFirst();
    }

    /**
     * 查询会话下的动作提案。
     *
     * @param sessionId 会话编号
     * @return 提案列表
     */
    public List<AgentActionProposal> listProposals(String sessionId) {
        return jdbcTemplate.query(
                "SELECT proposal_id, session_id, operator_id, action, target_ref, params_json, reason, risk_note, "
                        + "status, expires_at, created_at, decided_at, decided_by, result_json "
                        + "FROM agent_action_proposal WHERE session_id = ? ORDER BY created_at ASC",
                (rs, rowNum) -> new AgentActionProposal(
                        rs.getString("proposal_id"),
                        rs.getString("session_id"),
                        rs.getString("operator_id"),
                        rs.getString("action"),
                        rs.getString("target_ref"),
                        rs.getString("params_json"),
                        rs.getString("reason"),
                        rs.getString("risk_note"),
                        rs.getString("status"),
                        fromUtcDateTime(rs.getTimestamp("expires_at")),
                        fromUtcDateTime(rs.getTimestamp("created_at")),
                        fromUtcDateTime(rs.getTimestamp("decided_at")),
                        rs.getString("decided_by"),
                        rs.getString("result_json")),
                sessionId);
    }

    /**
     * 原子认领待执行提案：将 PENDING 或超过执行租约的 EXECUTING 置为 EXECUTING。
     *
     * @param proposalId 提案编号
     * @param operatorId 确认管理员标识
     * @param now        当前时间
     * @param staleBefore 可回收的 EXECUTING 认领时间上限
     * @return 是否认领成功
     */
    public boolean claimProposalForExecution(String proposalId, String operatorId, Instant now,
                                             Instant staleBefore) {
        int rows = jdbcTemplate.update(
                "UPDATE agent_action_proposal SET status = 'EXECUTING', decided_at = ?, decided_by = ? "
                        + "WHERE proposal_id = ? AND expires_at > ? "
                        + "AND (status = 'PENDING' "
                        + "OR (status = 'EXECUTING' AND decided_at IS NOT NULL AND decided_at <= ?))",
                toUtcDateTime(now), operatorId, proposalId, toUtcDateTime(now), toUtcDateTime(staleBefore));
        return rows == 1;
    }

    /**
     * 完成已认领提案的执行状态更新（EXECUTED/FAILED）。
     *
     * @param proposalId 提案编号
     * @param status     新状态
     * @param decidedAt  决定时间
     * @param decidedBy  决定人
     * @param resultJson 结果 JSON
     * @return 受影响行数
     */
    public int completeProposalExecution(String proposalId, String status, Instant decidedAt,
                                         String decidedBy, String resultJson) {
        return jdbcTemplate.update(
                "UPDATE agent_action_proposal SET status = ?, decided_at = ?, decided_by = ?, result_json = ? "
                        + "WHERE proposal_id = ? AND status = 'EXECUTING'",
                status, toUtcDateTime(decidedAt), decidedBy, resultJson, proposalId);
    }

    /**
     * 更新仍为 PENDING 的提案状态（拒绝/过期）。
     *
     * @param proposalId 提案编号
     * @param status     新状态
     * @param decidedAt  决定时间
     * @param decidedBy  决定人
     * @param resultJson 结果 JSON
     * @return 受影响行数
     */
    public int updatePendingProposalStatus(String proposalId, String status, Instant decidedAt,
                                           String decidedBy, String resultJson) {
        return jdbcTemplate.update(
                "UPDATE agent_action_proposal SET status = ?, decided_at = ?, decided_by = ?, result_json = ? "
                        + "WHERE proposal_id = ? AND status = 'PENDING'",
                status, toUtcDateTime(decidedAt), decidedBy, resultJson, proposalId);
    }

    /**
     * 写入审计记录。
     *
     * @param sessionId  会话编号（可空）
     * @param operatorId 管理员标识
     * @param event      事件名
     * @param detailJson 详情 JSON
     * @param traceId    追踪标识
     * @param now        当前时间
     */
    public void insertAudit(String sessionId, String operatorId, String event, String detailJson,
                            String traceId, Instant now) {
        jdbcTemplate.update(
                "INSERT INTO agent_audit (session_id, operator_id, event, detail_json, trace_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                sessionId, operatorId, event, detailJson, traceId, toUtcDateTime(now));
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant fromUtcDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }
}
