package cn.edu.cumt.campus.governance.application.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AgentIntentParser 规则解析单元测试。
 */
class AgentIntentParserTest {

    @Test
    @DisplayName("待受理工单查询解析为 TICKET_LIST 且状态 PENDING")
    void parsesTicketListWithPendingStatus() {
        AgentIntent intent = AgentIntentParser.parse("今天有哪些待受理工单");
        assertEquals(AgentIntentParser.INTENT_TICKET_LIST, intent.intent());
        assertEquals("PENDING", intent.status());
    }

    @Test
    @DisplayName("工单号解析为 TICKET_DETAIL")
    void parsesTicketDetail() {
        String ticketNo = "FB-20261216-7000000000000000";
        AgentIntent intent = AgentIntentParser.parse(ticketNo + " 现在什么状态");
        assertEquals(AgentIntentParser.INTENT_TICKET_DETAIL, intent.intent());
        assertEquals(ticketNo, intent.ticketNo());
    }

    @Test
    @DisplayName("受理动作解析为 ACTION 且 action=ACCEPT")
    void parsesAcceptAction() {
        String ticketNo = "FB-20261216-7000000000000001";
        AgentIntent intent = AgentIntentParser.parse("受理 " + ticketNo);
        assertEquals(AgentIntentParser.INTENT_ACTION, intent.intent());
        assertEquals("ACCEPT", intent.action());
        assertEquals(ticketNo, intent.ticketNo());
    }

    @Test
    @DisplayName("核实动作解析参数 affectsUse 与 conclusion")
    void parsesVerifyActionWithParams() {
        String ticketNo = "FB-20261216-7000000000000002";
        AgentIntent intent = AgentIntentParser.parse("核实 " + ticketNo + " affectsUse=false conclusion=不影响使用");
        assertEquals(AgentIntentParser.INTENT_ACTION, intent.intent());
        assertEquals("VERIFY", intent.action());
        assertEquals("false", intent.params().get("affectsUse"));
        assertEquals("不影响使用", intent.params().get("conclusion"));
    }

    @Test
    @DisplayName("重复反馈查询解析为 RELATION_CANDIDATES")
    void parsesRelationCandidates() {
        String ticketNo = "FB-20261216-7000000000000003";
        AgentIntent intent = AgentIntentParser.parse(ticketNo + " 有没有重复反馈");
        assertEquals(AgentIntentParser.INTENT_RELATION_CANDIDATES, intent.intent());
        assertEquals(ticketNo, intent.ticketNo());
    }

    @Test
    @DisplayName("运营报告请求解析日期与教室")
    void parsesCreateReportScope() {
        AgentIntent intent = AgentIntentParser.parse("导出 2026-12-20 教室 B2-B204 的运营报告");
        assertEquals(AgentIntentParser.INTENT_CREATE_REPORT, intent.intent());
        assertEquals("2026-12-20", intent.date());
        assertEquals("B2-B204", intent.roomId());
        assertEquals("CREATE_REPORT", intent.action());
    }

    @Test
    @DisplayName("分类统计解析分组维度")
    void parsesStatisticsGroupBy() {
        AgentIntent intent = AgentIntentParser.parse("按状态统计工单");
        assertEquals(AgentIntentParser.INTENT_TICKET_STATS, intent.intent());
        assertEquals("status", intent.groupBy());
    }

    @Test
    @DisplayName("健康事件、效能摘要与兜底帮助意图")
    void parsesHealthEfficiencyAndHelp() {
        assertEquals(AgentIntentParser.INTENT_HEALTH_EVENTS, AgentIntentParser.parse("查看健康事件").intent());
        assertEquals(AgentIntentParser.INTENT_EFFICIENCY, AgentIntentParser.parse("给我一份效能摘要").intent());
        AgentIntent help = AgentIntentParser.parse("你好");
        assertEquals(AgentIntentParser.INTENT_HELP, help.intent());
        assertNull(help.ticketNo());
        assertTrue(help.params().isEmpty());
    }
}
