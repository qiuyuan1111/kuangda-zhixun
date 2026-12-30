package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.SlotWindow;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentReplyTemplatesTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 28);
    private static final OffsetDateTime CAPTURE = OffsetDateTime.of(2026, 12, 28, 9, 58, 30, 0, ZoneOffset.ofHours(8));

    @Test
    void openingRuleListsToolWindowsAndFallsBackToFrozenWindowOnlyWhenMissing() {
        OpeningSlotMapping mapping = new OpeningSlotMapping(
                Map.of("S1", "1-2", "S2", "1-2", "S3", "3-4"),
                Map.of("1-2", new SlotWindow(LocalTime.of(8, 0), LocalTime.of(9, 40))));

        String text = AgentReplyTemplates.openingRule(mapping);

        assertTrue(text.contains("第1-2节 08:00-09:40"), text);
        assertTrue(text.contains("第3-4节 10:15-12:00"), text);
        assertFalse(text.contains("S1"), "面向用户不展示内部时段编号：" + text);
        assertFalse(text.contains("S3"), "面向用户不展示内部时段编号：" + text);
        assertTrue(AgentReplyTemplates.openingRule(null).contains("暂未查询到"));
    }

    @Test
    void buildingDirectoryFiltersByAskedTypeAndNamesId() {
        List<BuildingBrief> buildings = List.of(
                new BuildingBrief("J1", "教1楼", "TEACHING"),
                new BuildingBrief("DORM-MEI", "梅苑学生公寓", "DORM"));

        String teaching = AgentReplyTemplates.buildingDirectory(buildings, "学校有哪些教学楼");
        assertTrue(teaching.contains("教1楼（J1）"), teaching);
        assertFalse(teaching.contains("梅苑"), teaching);

        String dorm = AgentReplyTemplates.buildingDirectory(buildings, "宿舍有哪些");
        assertTrue(dorm.contains("梅苑学生公寓（DORM-MEI）"), dorm);
        assertFalse(dorm.contains("教1楼"), dorm);

        assertTrue(AgentReplyTemplates.buildingDirectory(List.of(), "有哪些楼").contains("暂未查询到"));
    }

    @Test
    void roomListCountsDistinctRoomsFromEligibilitySnapshot() {
        List<RoomEligibility> rooms = List.of(
                room("J1-305", "305", RoomEligibility.AVAILABLE, false, null),
                room("J1-306", "306", RoomEligibility.UNAVAILABLE, false, "NOT_OPEN"));

        String text = AgentReplyTemplates.roomList(new BuildingBrief("J1", "教1楼", "TEACHING"), rooms);

        assertTrue(text.contains("教1楼共有 2 间教室：305、306"), text);
        assertTrue(AgentReplyTemplates.roomList(
                new BuildingBrief("J1", "教1楼", "TEACHING"), List.of()).contains("暂未查询到"));
    }

    @Test
    void roomStatusUsesOnlyToolNumbersAndNeverFabricatesZero() {
        RoomEligibility open = room("J1-305", "305", RoomEligibility.AVAILABLE, false, null);
        MonitorFrame frame = new MonitorFrame("J1-305", 1, CAPTURE.toInstant(), List.of());

        String fresh = AgentReplyTemplates.roomStatus("教1楼 305", DATE, "S5", open, frame,
                new SeatEvaluation(3, StaleState.FRESH, CAPTURE, null));
        assertTrue(fresh.contains("当前有 3 个可推荐空座"), fresh);
        assertTrue(fresh.contains("采集时间 09:58"), fresh);

        String noMonitor = AgentReplyTemplates.roomStatus("教1楼 305", DATE, "S5", open, null, null);
        assertTrue(noMonitor.contains("暂无最新监测数据"), noMonitor);
        assertFalse(noMonitor.contains("0 个"), noMonitor);

        String expired = AgentReplyTemplates.roomStatus("教1楼 305", DATE, "S5", open, frame,
                new SeatEvaluation(null, StaleState.EXPIRED, CAPTURE, "MONITOR_EXPIRED"));
        assertTrue(expired.contains("已超过时效"), expired);
        assertFalse(expired.contains("0 个"), expired);

        String restrictedUnknown = AgentReplyTemplates.roomStatus("教1楼 305", DATE, "S5", open, frame,
                new SeatEvaluation(null, StaleState.UNKNOWN, CAPTURE, "RESTRICTION_UNAVAILABLE"));
        assertTrue(restrictedUnknown.contains("暂无法确认座位限制信息"), restrictedUnknown);
        assertFalse(restrictedUnknown.contains("0 个"), restrictedUnknown);
    }

    @Test
    void roomStatusReportsClosedOrTemporarilyClosedFromEligibility() {
        String closed = AgentReplyTemplates.roomStatus("教1楼 305", DATE, "S5",
                room("J1-305", "305", RoomEligibility.UNAVAILABLE, false, "NOT_OPEN"), null, null);
        assertTrue(closed.contains("暂不开放（原因：当前不在开放时段）"), closed);
        assertFalse(closed.contains("NOT_OPEN"), closed);

        String noNotice = AgentReplyTemplates.roomStatus("教1楼 305", DATE, "S5",
                room("J1-305", "305", RoomEligibility.UNAVAILABLE, false, "NO_NOTICE"), null, null);
        assertTrue(noNotice.contains("暂不开放（原因：暂无开放通知）"), noNotice);
        assertFalse(noNotice.contains("NO_NOTICE"), noNotice);

        String temporary = AgentReplyTemplates.roomStatus("教1楼 305", DATE, "S5",
                room("J1-305", "305", RoomEligibility.AVAILABLE, true, "CLOSED"), null, null);
        assertTrue(temporary.contains("临时关闭，暂不开放（原因：临时关闭）"), temporary);
    }

    private static RoomEligibility room(String roomId, String roomNo, String eligibility,
                                        boolean temporarilyClosed, String reason) {
        return new RoomEligibility(roomId, "J1", "教1楼", 3, roomNo, "公用多媒体", eligibility,
                reason, temporarilyClosed, "NTC-1", "RULE-1", "2026-12-28T08:00:00+08:00",
                "2027-01-04T22:00:00+08:00");
    }
}