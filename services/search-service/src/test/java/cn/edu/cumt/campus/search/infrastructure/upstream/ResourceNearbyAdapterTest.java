package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C-08 IF-A-02 单间到达时刻资格适配与 IF-A-11a doubleSlots 起止时刻解析。
 */
class ResourceNearbyAdapterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static class StubHttp extends UpstreamHttpClient {
        final List<String[]> calls = new ArrayList<>();
        JsonNode next;

        StubHttp() {
            super(new SearchProperties(), MAPPER);
        }

        @Override
        public JsonNode get(String baseUrl, String path, String query, String traceId) {
            calls.add(new String[]{path, query});
            return next;
        }
    }

    private static JsonNode json(String raw) {
        try {
            return MAPPER.readTree(raw);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void openingRuleDoubleSlotWindowsDriveArrivalSlotSelection() {
        StubHttp http = new StubHttp();
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(http, new SearchProperties());
        http.next = json("""
                {"slotMapping":{"doubleSlots":{
                  "3-4":{"slots":["S3","S4"],"start":"10:10","end":"12:00"},
                  "5-6":{"slots":["S5","S6"],"start":"14:00","end":"15:40"}
                }}}
                """);
        OpeningSlotMapping mapping = adapter.getOpeningSlotMapping("trace");
        assertEquals("S3", mapping.slotAt(LocalTime.of(10, 30)).orElseThrow().slot());
        assertEquals("3-4", mapping.slotAt(LocalTime.of(10, 30)).orElseThrow().periodPair());
        assertEquals("S5", mapping.slotAt(LocalTime.of(14, 10)).orElseThrow().slot());
        assertEquals("S5", mapping.slotAt(LocalTime.of(13, 50)).orElseThrow().slot(),
                "窗口外取最近双节段");
    }

    @Test
    void availableResponseWithMismatchedRoomDateOrSlotIsUpstreamError() {
        String[] responses = {
                """
                {"roomId":"J1-999","date":"2026-12-17","slot":"S3","periodPair":"3-4",
                 "eligibility":"AVAILABLE","reason":null,
                 "noticeVersion":null,"ruleVersion":"R-1","validFrom":null,"validTo":null}
                """,
                """
                {"roomId":"J1-305","date":"2026-12-18","slot":"S3","periodPair":"3-4",
                 "eligibility":"AVAILABLE","reason":null,
                 "noticeVersion":null,"ruleVersion":"R-1","validFrom":null,"validTo":null}
                """,
                """
                {"roomId":"J1-305","date":"2026-12-17","slot":"S4","periodPair":"3-4",
                 "eligibility":"AVAILABLE","reason":null,
                 "noticeVersion":null,"ruleVersion":"R-1","validFrom":null,"validTo":null}
                """
        };
        String[] mismatchedFields = {"roomId", "date", "slot"};
        for (int i = 0; i < responses.length; i++) {
            StubHttp http = new StubHttp();
            ResourceHttpAdapter adapter = new ResourceHttpAdapter(http, new SearchProperties());
            http.next = json(responses[i]);
            UpstreamUnavailableException ex = assertThrows(UpstreamUnavailableException.class,
                    () -> adapter.getRoomEligibility("J1-305", LocalDate.parse("2026-12-17"), "S3", "trace"),
                    "错配 " + mismatchedFields[i] + " 的 AVAILABLE 响应必须按上游异常拒绝");
            assertTrue(ex.getMessage().contains(mismatchedFields[i]),
                    "异常信息需标明错配字段 " + mismatchedFields[i]);
        }
    }

    @Test
    void roomEligibilityCallsIfA02AndParsesTwoStateResult() {
        StubHttp http = new StubHttp();
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(http, new SearchProperties());
        http.next = json("""
                {"roomId":"J1-305","date":"2026-12-17","slot":"S3","periodPair":"3-4",
                 "eligibility":"UNAVAILABLE","reason":"CLOSED",
                 "noticeVersion":"N-1","ruleVersion":"R-1",
                 "validFrom":"2026-12-17T10:10:00+08:00","validTo":"2026-12-17T12:00:00+08:00"}
                """);
        Optional<RoomEligibility> result =
                adapter.getRoomEligibility("J1-305", LocalDate.parse("2026-12-17"), "S3", "trace");

        assertTrue(result.isPresent());
        assertEquals("UNAVAILABLE", result.get().eligibility());
        assertEquals("CLOSED", result.get().reason());
        assertEquals(1, http.calls.size());
        assertEquals("/api/v1/resource/rooms/J1-305/eligibility", http.calls.get(0)[0]);
        assertTrue(http.calls.get(0)[1].contains("date=2026-12-17"));
        assertTrue(http.calls.get(0)[1].contains("slot=S3"));
    }
}