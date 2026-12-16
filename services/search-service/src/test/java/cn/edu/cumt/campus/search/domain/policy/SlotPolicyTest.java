package cn.edu.cumt.campus.search.domain.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SlotPolicyTest {

    @Test
    void parsesValidSlotsAndRejectsInvalid() {
        assertEquals(1, SlotPolicy.parseSlotNo("S1"));
        assertEquals(12, SlotPolicy.parseSlotNo("S12"));
        assertEquals(7, SlotPolicy.parseSlotNo(" S7 "));
        assertNull(SlotPolicy.parseSlotNo("s7"));
        assertNull(SlotPolicy.parseSlotNo("S0"));
        assertNull(SlotPolicy.parseSlotNo("S13"));
        assertNull(SlotPolicy.parseSlotNo("1-2"));
        assertNull(SlotPolicy.parseSlotNo(null));
    }

    @Test
    void mapsSlotToPeriodPairAndNoticeSlot() {
        assertEquals("1-2", SlotPolicy.toPeriodPair(1));
        assertEquals("1-2", SlotPolicy.toPeriodPair(2));
        assertEquals("3-4", SlotPolicy.toPeriodPair(3));
        assertEquals("11-12", SlotPolicy.toPeriodPair(11));
        assertEquals("S3-S4", SlotPolicy.toNoticeSlot("3-4"));
        assertEquals("S1-S2", SlotPolicy.toNoticeSlot("1-2"));
        assertNull(SlotPolicy.toNoticeSlot(null));
    }
}
