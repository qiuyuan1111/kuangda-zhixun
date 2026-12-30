package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.agent.AgentIntent;
import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.model.agent.SlotName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 确定性槽位解析器边界：跨节段歧义、下午/晚上小时换算。
 */
class DeterministicIntentParserTest {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private final DeterministicIntentParser parser = new DeterministicIntentParser();
    private final AgentParseContext context = new AgentParseContext(
            LocalDate.of(2026, 12, 17),
            OffsetDateTime.of(2026, 12, 17, 8, 0, 0, 0, java.time.ZoneOffset.ofHours(8)),
            List.of(new BuildingBrief("J1", "教1楼", "TEACHING")));

    @Test
    void standardDoublePeriodRangeMapsToFirstSlotWithoutAmbiguity() {
        ParsedIntent parsed = parser.parse("明天第3-4节教1楼至少5个空座", context);

        assertEquals("S3", parsed.slot(), "3-4节是一个双节段，内部映射到 S3，不向用户追问 S 编号");
        assertFalse(parsed.ambiguousSlots().contains(SlotName.SLOT));
        assertEquals(Set.of(), parsed.invalidSlots());

        ParsedIntent crossPair = parser.parse("明天4-5节教1楼至少5个空座", context);
        assertNull(crossPair.slot(), "4-5节跨越两个双节段，无法映射到单个双节段");
        assertTrue(crossPair.ambiguousSlots().contains(SlotName.SLOT));
    }

    @Test
    void arrivalCueSupportsGoAndLocationPrefixDoesNotTreatStartAsTarget() {
        ParsedIntent go = parser.parse("明天下午3点去教1楼", context);
        assertEquals(15, go.arriveAt().getHour());
        assertEquals("J1", go.building());

        AgentParseContext prefixedContext = new AgentParseContext(context.today(), context.now(), List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("J1", "教1楼", "TEACHING"),
                new BuildingBrief("J2", "教2楼", "TEACHING")));
        ParsedIntent prefixed = parser.parse("从宿舍1出发，去教2楼。明天下午3点去", prefixedContext);
        assertEquals("D1", prefixed.startPlace());
        assertEquals("J2", prefixed.building());
        assertFalse(prefixed.ambiguousSlots().contains(SlotName.BUILDING));

        ParsedIntent genericDorm = parser.parse("我在宿舍，附近", prefixedContext);
        assertNull(genericDorm.startPlace(), "泛称宿舍不得猜测成具体楼栋");

        AgentParseContext numberedContext = new AgentParseContext(context.today(), context.now(), List.of(
                new BuildingBrief("B1", "博学楼1号楼", "TEACHING"),
                new BuildingBrief("B2", "博学楼2号楼", "TEACHING")));
        ParsedIntent numbered = parser.parse("从博学楼1号楼出发，去博学楼2号楼。现在附近有空教室吗？", numberedContext);
        assertEquals("B1", numbered.startPlace());
        assertEquals("B2", numbered.building());
        assertFalse(numbered.ambiguousSlots().contains(SlotName.BUILDING));
    }

    @Test
    void studentAliasesMapToCanonicalBuildingIdsAndDormIsStartOnly() {
        AgentParseContext aliasContext = new AgentParseContext(context.today(), context.now(), List.of(
                new BuildingBrief("B1", "博学楼1号楼", "TEACHING"),
                new BuildingBrief("B2", "博学楼2号楼", "TEACHING"),
                new BuildingBrief("B5", "博学楼5号楼", "TEACHING"),
                new BuildingBrief("DORM-MEI", "梅苑学生公寓", "DORM"),
                new BuildingBrief("DORM-TAO", "桃苑学生公寓", "DORM")));

        ParsedIntent meiToBo = parser.parse("从梅一出发，去博二，附近有空教室吗？", aliasContext);
        assertEquals("DORM-MEI", meiToBo.startPlace());
        assertEquals("B2", meiToBo.building());
        assertTrue(meiToBo.tide());
        assertTrue(meiToBo.ambiguousSlots().isEmpty());
        assertTrue(meiToBo.invalidSlots().isEmpty());

        ParsedIntent bareMei = parser.parse("梅二附近有空教室吗？", aliasContext);
        assertEquals("DORM-MEI", bareMei.startPlace(), "梅一/梅二/梅都映射到梅苑学生公寓");
        assertNull(bareMei.building(), "宿舍不得被识别为目标教学楼");
        assertTrue(bareMei.tide());

        ParsedIntent taoToBo = parser.parse("从桃苑出发去博五", aliasContext);
        assertEquals("DORM-TAO", taoToBo.startPlace());
        assertEquals("B5", taoToBo.building());

        ParsedIntent boToBo = parser.parse("从博一出发，去博二", aliasContext);
        assertEquals("B1", boToBo.startPlace());
        assertEquals("B2", boToBo.building());

        ParsedIntent unknownBo = parser.parse("去博六附近", aliasContext);
        assertNull(unknownBo.building());
        assertTrue(unknownBo.invalidSlots().contains(SlotName.BUILDING));

        ParsedIntent occupancy = parser.parse("博二现在大概多少人？", aliasContext);
        assertEquals("B2", occupancy.building());
        assertNull(occupancy.startPlace());
        assertTrue(occupancy.tide(), "人数/空教室询问即使没有起点也走预测分支");

        ParsedIntent normalSeatQuestion = parser.parse("博二现在有空座吗？", aliasContext);
        assertEquals(AgentIntent.SEARCH, normalSeatQuestion.intent(),
                "未带具体房号的普通有空座问句仍是寻座查询，不得被教室状态意图抢占");
        assertEquals("B2", normalSeatQuestion.building());
    }

    @Test
    void relativeArrivalDurationsShiftFromNowWhileCurrentQueryKeepsNow() {
        ParsedIntent current = parser.parse("教1楼现在大概多少人？", context);
        assertEquals("J1", current.building());
        assertNull(current.arriveAt(), "现在查询不设置 future arriveAt，直接按当前时刻调用");
        assertTrue(current.tide());

        ParsedIntent minutes = parser.parse("教1楼30分钟后大概多少人？", context);
        assertEquals(OffsetDateTime.of(2026, 12, 17, 8, 30, 0, 0, java.time.ZoneOffset.ofHours(8)),
                minutes.arriveAt());

        ParsedIntent halfHour = parser.parse("教1楼半个小时后大概多少人？", context);
        assertEquals(OffsetDateTime.of(2026, 12, 17, 8, 30, 0, 0, java.time.ZoneOffset.ofHours(8)),
                halfHour.arriveAt());

        ParsedIntent oneHalfHours = parser.parse("教1楼一个半小时后大概多少人？", context);
        assertEquals(OffsetDateTime.of(2026, 12, 17, 9, 30, 0, 0, java.time.ZoneOffset.ofHours(8)),
                oneHalfHours.arriveAt());

        ParsedIntent twoHours = parser.parse("过两个小时去教1楼", context);
        assertEquals(OffsetDateTime.of(2026, 12, 17, 10, 0, 0, 0, java.time.ZoneOffset.ofHours(8)),
                twoHours.arriveAt());

        ParsedIntent invalid = parser.parse("教1楼0分钟后大概多少人？", context);
        assertNull(invalid.arriveAt());
        assertTrue(invalid.invalidSlots().contains(SlotName.ARRIVE_AT));
    }

    @Test
    void explicitFutureTimeParsesWithoutRouteCueAndRouteWithoutTimeKeepsCurrent() {
        AgentParseContext aliasContext = new AgentParseContext(context.today(), context.now(), List.of(
                new BuildingBrief("D1", "宿舍1", "DORM"),
                new BuildingBrief("B2", "博学楼2号楼", "TEACHING")));

        ParsedIntent futureWithoutCue = parser.parse("博二明天10点大概多少人？", aliasContext);
        assertEquals("B2", futureWithoutCue.building());
        assertNull(futureWithoutCue.startPlace());
        assertEquals(LocalDate.of(2026, 12, 18), futureWithoutCue.arriveAt().toLocalDate());
        assertEquals(10, futureWithoutCue.arriveAt().getHour());
        assertTrue(futureWithoutCue.tide());

        ParsedIntent routeWithoutTime = parser.parse("从宿舍1出发去博二", aliasContext);
        assertEquals("D1", routeWithoutTime.startPlace());
        assertEquals("B2", routeWithoutTime.building());
        assertNull(routeWithoutTime.arriveAt(), "只给起点不说未来时间时不自动加路程时间");
    }

    @Test
    void startPhraseDoesNotSwallowDestinationOrUnknownTargetWithStart() {
        AgentParseContext ctx = new AgentParseContext(context.today(), context.now(), List.of(
                new BuildingBrief("DORM-MEI", "梅苑学生公寓", "DORM"),
                new BuildingBrief("B1", "博学楼1号楼", "TEACHING"),
                new BuildingBrief("B2", "博学楼2号楼", "TEACHING")));

        // 带起点时的未知目标楼：不得因跳过未知校验而静默丢掉“去博六”
        ParsedIntent unknown = parser.parse("从梅一出发，去博六，附近有空教室吗？", ctx);
        assertEquals("DORM-MEI", unknown.startPlace());
        assertNull(unknown.building());
        assertTrue(unknown.invalidSlots().contains(SlotName.BUILDING));
        assertTrue(unknown.ambiguousSlots().isEmpty());

        // 起点与目的地为同一栋楼：目的地应照常解析，不得被起点排除逻辑吃掉
        ParsedIntent sameBuilding = parser.parse("从博一出发，去博一，附近有空教室吗？", ctx);
        assertEquals("B1", sameBuilding.startPlace());
        assertEquals("B1", sameBuilding.building());
        assertTrue(sameBuilding.invalidSlots().isEmpty());
        assertTrue(sameBuilding.ambiguousSlots().isEmpty());
        assertTrue(sameBuilding.tide());
    }

    @Test
    void infoIntentsAreDetectedWithoutPreemptingNormalSeatSearch() {
        ParsedIntent openRule = parser.parse("教1楼开放时间是什么", context);
        assertEquals(AgentIntent.OPEN_RULE, openRule.intent());
        assertFalse(openRule.tide());
        assertTrue(openRule.invalidSlots().isEmpty());
        assertEquals("J1", openRule.building());

        ParsedIntent directory = parser.parse("学校有哪些教学楼", context);
        assertEquals(AgentIntent.ROOM_INFO, directory.intent());
        assertNull(directory.building());
        assertFalse(directory.tide());

        ParsedIntent rooms = parser.parse("教1楼有哪些教室", context);
        assertEquals(AgentIntent.ROOM_INFO, rooms.intent());
        assertEquals("J1", rooms.building());

        ParsedIntent status = parser.parse("教1楼305现在有空座吗", context);
        assertEquals(AgentIntent.ROOM_STATUS, status.intent());
        assertEquals("J1", status.building());
        assertEquals("305", status.roomNo());
        assertFalse(status.tide());

        ParsedIntent statusWithQuestion = parser.parse("教1楼305现在有没有空座", context);
        assertEquals(AgentIntent.ROOM_STATUS, statusWithQuestion.intent());
        assertEquals("305", statusWithQuestion.roomNo());

        ParsedIntent statusWithoutRoom = parser.parse("教1楼现在有课吗", context);
        assertEquals(AgentIntent.ROOM_STATUS, statusWithoutRoom.intent());
        assertNull(statusWithoutRoom.roomNo());

        ParsedIntent normalSearch = parser.parse("明天 S3 教1楼有空座吗", context);
        assertEquals(AgentIntent.SEARCH, normalSearch.intent());
        assertEquals("J1", normalSearch.building());
        assertFalse(normalSearch.tide());

        ParsedIntent unknownBuilding = parser.parse("教9楼有哪些教室", context);
        assertEquals(AgentIntent.ROOM_INFO, unknownBuilding.intent());
        assertTrue(unknownBuilding.invalidSlots().contains(SlotName.BUILDING));
    }

    @Test
    void afternoonAndEveningArrivalHoursAreConvertedTo24HourClock() {
        ParsedIntent afternoon = parser.parse("明天下午3点到教1楼", context);
        assertEquals(15, afternoon.arriveAt().getHour());
        assertEquals(0, afternoon.arriveAt().getMinute());

        ParsedIntent evening = parser.parse("明天晚上7点半到教1楼", context);
        assertEquals(19, evening.arriveAt().getHour());
        assertEquals(30, evening.arriveAt().getMinute());
    }
}