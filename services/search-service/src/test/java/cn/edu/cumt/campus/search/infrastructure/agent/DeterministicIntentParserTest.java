package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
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
    void slotRangeAcrossTwoPeriodsIsAmbiguousInsteadOfSilentlyTakingStart() {
        ParsedIntent parsed = parser.parse("明天第3-4节教1楼至少5个空座", context);

        assertNull(parsed.slot());
        assertTrue(parsed.ambiguousSlots().contains(SlotName.SLOT));
        assertEquals(Set.of(), parsed.invalidSlots());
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