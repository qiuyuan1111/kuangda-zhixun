package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上游适配器解析与故障降级：分页合并、超上限拒绝、非法日期包装、404 无快照、缺失 layoutVersion。
 */
class UpstreamAdaptersTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.parse("2026-12-17");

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

        @Override
        public JsonNode getAllowNotFound(String baseUrl, String path, String query, String traceId) {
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
    void resourceAdapterMergesPaginationAndParsesScopes() {
        StubHttp http = new StubHttp();
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(http, new SearchProperties());

        // 第一页：total=2, pageSize=1 触发第二页请求
        String page1 = "{\"items\":[{\"roomId\":\"J1-305\",\"buildingId\":\"J1\",\"floor\":3,"
                + "\"roomNo\":\"305\",\"venueCategory\":\"公用多媒体\",\"eligibility\":\"AVAILABLE\"}],"
                + "\"unavailableScopes\":[{\"campus\":\"C1\",\"buildingId\":\"J2\",\"date\":\"2026-12-17\","
                + "\"periodPair\":\"3-4\",\"reason\":\"SOURCE_UNAVAILABLE\"}],"
                + "\"snapshotVersion\":\"SNAP-1\",\"page\":1,\"pageSize\":1,\"total\":2}";
        String page2 = "{\"items\":[{\"roomId\":\"J1-306\",\"buildingId\":\"J1\",\"floor\":3,"
                + "\"roomNo\":\"306\",\"eligibility\":\"UNAVAILABLE\"}],"
                + "\"unavailableScopes\":[],\"snapshotVersion\":\"SNAP-1\",\"page\":2,\"pageSize\":1,\"total\":2}";
        StubHttpSequence seq = new StubHttpSequence(page1, page2);
        adapter = new ResourceHttpAdapter(seq, new SearchProperties());

        EligibilitySnapshot snapshot = adapter.listRoomEligibility(DATE, "S3", "J1", "trace-1");
        assertEquals(2, snapshot.items().size());
        assertEquals("J1-305", snapshot.items().get(0).roomId());
        assertEquals("J1-306", snapshot.items().get(1).roomId());
        assertEquals(1, snapshot.unavailableScopes().size());
        assertEquals("J2", snapshot.unavailableScopes().get(0).buildingId());
        assertEquals("SNAP-1", snapshot.snapshotVersion());
        assertEquals(2, seq.calls.size());
        assertTrue(seq.calls.get(0)[1].contains("building=J1"));
        assertTrue(seq.calls.get(1)[1].contains("page=2"));
    }

    @Test
    void resourceAdapterRejectsSnapshotVersionDriftAcrossPages() {
        String page1 = "{\"items\":[{\"roomId\":\"J1-305\",\"buildingId\":\"J1\",\"floor\":3,"
                + "\"roomNo\":\"305\",\"venueCategory\":\"公用多媒体\",\"eligibility\":\"AVAILABLE\"}],"
                + "\"unavailableScopes\":[{\"campus\":\"C1\",\"buildingId\":\"J2\",\"date\":\"2026-12-17\","
                + "\"periodPair\":\"3-4\",\"reason\":\"SOURCE_UNAVAILABLE\"}],"
                + "\"snapshotVersion\":\"SNAP-1\",\"page\":1,\"pageSize\":1,\"total\":2}";
        String page2 = "{\"items\":[{\"roomId\":\"J1-306\",\"buildingId\":\"J1\",\"floor\":3,"
                + "\"roomNo\":\"306\",\"eligibility\":\"UNAVAILABLE\"}],"
                + "\"unavailableScopes\":[],\"snapshotVersion\":\"SNAP-2\",\"page\":2,\"pageSize\":1,\"total\":2}";
        StubHttpSequence seq = new StubHttpSequence(page1, page2);
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(seq, new SearchProperties());

        UpstreamUnavailableException ex = assertThrows(UpstreamUnavailableException.class,
                () -> adapter.listRoomEligibility(DATE, "S3", "J1", "trace-1"));
        assertTrue(ex.getMessage().contains("snapshotVersion 不一致"));
        assertEquals(2, seq.calls.size());
    }

    @Test
    void resourceAdapterRejectsMissingSnapshotVersionOnAnyPage() {
        StubHttp firstMissing = new StubHttp();
        firstMissing.next = json("{\"items\":[],\"unavailableScopes\":[],"
                + "\"page\":1,\"pageSize\":20,\"total\":0}");
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(firstMissing, new SearchProperties());
        UpstreamUnavailableException first = assertThrows(UpstreamUnavailableException.class,
                () -> adapter.listRoomEligibility(DATE, "S3", "J1", "trace-1"));
        assertTrue(first.getMessage().contains("缺少 snapshotVersion"));

        String page1 = "{\"items\":[],\"unavailableScopes\":[],"
                + "\"snapshotVersion\":\"SNAP-1\",\"page\":1,\"pageSize\":1,\"total\":2}";
        String page2 = "{\"items\":[],\"unavailableScopes\":[],"
                + "\"snapshotVersion\":\" \",\"page\":2,\"pageSize\":1,\"total\":2}";
        StubHttpSequence seq = new StubHttpSequence(page1, page2);
        ResourceHttpAdapter second = new ResourceHttpAdapter(seq, new SearchProperties());
        UpstreamUnavailableException missingOnSecond = assertThrows(UpstreamUnavailableException.class,
                () -> second.listRoomEligibility(DATE, "S3", "J1", "trace-1"));
        assertTrue(missingOnSecond.getMessage().contains("第 2 页缺少 snapshotVersion"));
        assertEquals(2, seq.calls.size());
    }

    @Test
    void resourceAdapterMergesAndDeduplicatesScopesAcrossPagesWithSameSnapshot() {
        String page1 = "{\"items\":[{\"roomId\":\"J1-305\",\"buildingId\":\"J1\",\"floor\":3,"
                + "\"roomNo\":\"305\",\"venueCategory\":\"公用多媒体\",\"eligibility\":\"AVAILABLE\"}],"
                + "\"unavailableScopes\":[{\"campus\":\"C1\",\"buildingId\":\"J2\",\"date\":\"2026-12-17\","
                + "\"periodPair\":\"3-4\",\"reason\":\"SOURCE_UNAVAILABLE\"}],"
                + "\"snapshotVersion\":\"SNAP-1\",\"page\":1,\"pageSize\":1,\"total\":2}";
        String page2 = "{\"items\":[{\"roomId\":\"J1-306\",\"buildingId\":\"J1\",\"floor\":3,"
                + "\"roomNo\":\"306\",\"eligibility\":\"AVAILABLE\"}],"
                + "\"unavailableScopes\":[{\"campus\":\"C1\",\"buildingId\":\"J2\",\"date\":\"2026-12-17\","
                + "\"periodPair\":\"3-4\",\"reason\":\"SOURCE_UNAVAILABLE\"},"
                + "{\"campus\":\"C1\",\"buildingId\":\"J3\",\"date\":\"2026-12-17\","
                + "\"periodPair\":\"3-4\",\"reason\":\"NOTICE_CLOSED\"}],"
                + "\"snapshotVersion\":\"SNAP-1\",\"page\":2,\"pageSize\":1,\"total\":2}";
        StubHttpSequence seq = new StubHttpSequence(page1, page2);
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(seq, new SearchProperties());

        EligibilitySnapshot snapshot = adapter.listRoomEligibility(DATE, "S3", "J1", "trace-1");
        assertEquals(2, snapshot.items().size());
        assertEquals(2, snapshot.unavailableScopes().size());
        assertEquals("J2", snapshot.unavailableScopes().get(0).buildingId());
        assertEquals("J3", snapshot.unavailableScopes().get(1).buildingId());
        assertEquals("SNAP-1", snapshot.snapshotVersion());
    }

    @Test
    void resourceAdapterRejectsTruncatedEligibilityListInsteadOfSilentlyDropping() {
        // 始终返回 total 很大且无终止页 → 超过 MAX_PAGES=50 后必须报错
        StubHttp http = new StubHttp() {
            @Override
            public JsonNode get(String baseUrl, String path, String query, String traceId) {
                calls.add(new String[]{path, query});
                return json("{\"items\":[],\"unavailableScopes\":[],\"snapshotVersion\":\"SNAP-T\","
                        + "\"page\":1,\"pageSize\":1,\"total\":1000}");
            }
        };
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(http, new SearchProperties());
        UpstreamUnavailableException ex = assertThrows(UpstreamUnavailableException.class,
                () -> adapter.listRoomEligibility(DATE, "S3", null, "trace-1"));
        assertTrue(ex.getMessage().contains("分页超过上限"));
        assertEquals(50, http.calls.size());
    }

    @Test
    void resourceAdapterWrapsIllegalScopeDateAsUpstreamFailureNotClientBadRequest() {
        StubHttp http = new StubHttp();
        http.next = json("{\"items\":[],\"unavailableScopes\":[{\"buildingId\":\"J2\",\"date\":\"2026/12/17\"}],"
                + "\"snapshotVersion\":\"SNAP-1\",\"page\":1,\"pageSize\":20,\"total\":0}");
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(http, new SearchProperties());
        assertThrows(UpstreamUnavailableException.class,
                () -> adapter.listRoomEligibility(DATE, "S3", null, "trace-1"));
    }

    @Test
    void resourceAdapterParsesBuildingsCalendarAndOpeningRules() {
        StubHttp http = new StubHttp();
        ResourceHttpAdapter adapter = new ResourceHttpAdapter(http, new SearchProperties());

        http.next = json("{\"items\":[{\"buildingId\":\"J1\",\"buildingName\":\"J1楼\",\"buildingType\":\"TEACHING\"}]}");
        List<BuildingBrief> buildings = adapter.listBuildings("trace");
        assertEquals(1, buildings.size());
        assertEquals("J1", buildings.get(0).buildingId());

        http.next = json("{\"items\":[{\"calendarDate\":\"2026-12-17\",\"academicWeek\":16,"
                + "\"weekday\":4,\"dayType\":\"TEACHING_DAY\",\"collectionEnabled\":true}]}");
        Optional<CalendarDay> day = adapter.findCalendarDay(DATE, "trace");
        assertTrue(day.isPresent());
        assertEquals(16, day.get().academicWeek());

        http.next = json("{\"slotMapping\":{\"doubleSlots\":{"
                + "\"3-4\":{\"slots\":[\"S3\",\"S4\"]},\"1-2\":{\"slots\":[\"S1\",\"S2\"]}}}}");
        OpeningSlotMapping mapping = adapter.getOpeningSlotMapping("trace");
        assertEquals("3-4", mapping.periodPairFor("S3"));
        assertEquals("1-2", mapping.periodPairFor("S2"));
        assertNull(mapping.periodPairFor("S11"));
        assertNotNull(mapping);

        // 无规则时返回空映射（由应用层使用冻结默认口径）
        http.next = json("{}");
        assertTrue(adapter.getOpeningSlotMapping("trace").isEmpty());
    }

    @Test
    void monitorAdapterReturnsEmptyOn404AndParsesSeats() {
        StubHttp http = new StubHttp();
        MonitorHttpAdapter adapter = new MonitorHttpAdapter(http, new SearchProperties());

        http.next = null;
        assertTrue(adapter.getLatestState("J1-305", "trace").isEmpty());

        http.next = json("{\"roomId\":\"J1-305\",\"layoutVersion\":3,"
                + "\"captureTime\":\"2026-12-17T09:58:30+08:00\","
                + "\"seats\":[{\"posId\":\"P1\",\"state\":\"AVAILABLE\",\"valid\":true},"
                + "{\"posId\":\"P2\",\"state\":\"OCCUPIED\",\"valid\":false}]}");
        Optional<MonitorFrame> frame = adapter.getLatestState("J1-305", "trace");
        assertTrue(frame.isPresent());
        assertEquals(3, frame.get().layoutVersion());
        assertEquals(2, frame.get().seats().size());
        assertTrue(frame.get().seats().get(0).valid());
        assertNotNull(frame.get().captureTime());
    }

    @Test
    void governanceAdapterRequiresLayoutVersionAndParsesRestrictionItems() {
        StubHttp http = new StubHttp();
        GovernanceHttpAdapter adapter = new GovernanceHttpAdapter(http, new SearchProperties());

        assertThrows(UpstreamUnavailableException.class,
                () -> adapter.getRestrictionSnapshot("J1-305", null, "trace"));

        http.next = json("{\"roomId\":\"J1-305\",\"layoutVersion\":3,\"snapshotVersion\":7,"
                + "\"items\":[{\"posId\":\"P1\",\"restricted\":true,\"reason\":\"EXAM\"}]}");
        RestrictionSnapshot snapshot = adapter.getRestrictionSnapshot("J1-305", 3, "trace");
        assertEquals(1, snapshot.items().size());
        assertTrue(snapshot.items().get(0).restricted());
        assertEquals(7, snapshot.snapshotVersion());
    }

    @Test
    void monitorAdapterRejectsRoomIdMismatch() {
        StubHttp http = new StubHttp();
        MonitorHttpAdapter adapter = new MonitorHttpAdapter(http, new SearchProperties());
        http.next = json("{\"roomId\":\"J1-306\",\"layoutVersion\":3,"
                + "\"captureTime\":\"2026-12-17T09:58:30+08:00\","
                + "\"seats\":[{\"posId\":\"P1\",\"state\":\"AVAILABLE\",\"valid\":true}]}");
        assertThrows(UpstreamUnavailableException.class,
                () -> adapter.getLatestState("J1-305", "trace"));

        http.next = json("{\"layoutVersion\":3,\"captureTime\":\"2026-12-17T09:58:30+08:00\",\"seats\":[]}");
        assertThrows(UpstreamUnavailableException.class,
                () -> adapter.getLatestState("J1-305", "trace"));
    }

    @Test
    void governanceAdapterRejectsRoomIdMismatch() {
        StubHttp http = new StubHttp();
        GovernanceHttpAdapter adapter = new GovernanceHttpAdapter(http, new SearchProperties());
        http.next = json("{\"roomId\":\"J2-201\",\"layoutVersion\":3,\"snapshotVersion\":7,\"items\":[]}");
        assertThrows(UpstreamUnavailableException.class,
                () -> adapter.getRestrictionSnapshot("J1-305", 3, "trace"));

        http.next = json("{\"layoutVersion\":3,\"snapshotVersion\":7,\"items\":[]}");
        assertThrows(UpstreamUnavailableException.class,
                () -> adapter.getRestrictionSnapshot("J1-305", 3, "trace"));
    }

    /**
     * 按调用顺序返回不同页数据的 StubHttp。
     */
    private static class StubHttpSequence extends UpstreamHttpClient {
        final List<String[]> calls = new ArrayList<>();
        private final String[] pages;
        private int index;

        StubHttpSequence(String... pages) {
            super(new SearchProperties(), MAPPER);
            this.pages = pages;
        }

        @Override
        public JsonNode get(String baseUrl, String path, String query, String traceId) {
            calls.add(new String[]{path, query});
            String raw = pages[Math.min(index, pages.length - 1)];
            index++;
            return json(raw);
        }

        @Override
        public JsonNode getAllowNotFound(String baseUrl, String path, String query, String traceId) {
            return get(baseUrl, path, query, traceId);
        }
    }
}
