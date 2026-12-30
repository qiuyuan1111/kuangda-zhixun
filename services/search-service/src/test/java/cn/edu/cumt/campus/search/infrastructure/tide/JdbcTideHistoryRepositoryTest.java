package cn.edu.cumt.campus.search.infrastructure.tide;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JdbcTideHistoryRepositoryTest {

    private static final String ROOM = "B2-B204";
    private static final Instant CAPTURE = Instant.parse("2026-12-26T02:30:00Z");

    @Test
    void duplicateEventReturnsFalseAndDoesNotUpdateDailyAggregate() {
        StubJdbcTemplate jdbc = new StubJdbcTemplate();
        jdbc.consumedResult = 0;
        JdbcTideHistoryRepository repository = new JdbcTideHistoryRepository(jdbc);

        boolean applied = repository.record(frame(), LocalDate.of(2026, 12, 26), "S3");

        assertFalse(applied);
        assertEquals(1, jdbc.sql.size());
        assertTrue(jdbc.sql.get(0).contains("INSERT IGNORE INTO consumed_event"));
        assertEquals("550e8400-e29b-41d4-a716-000000000003", jdbc.args.get(0)[0]);
    }

    @Test
    void newEventRecordsDedupAndAccumulatesDailyAggregateInOneCall() {
        StubJdbcTemplate jdbc = new StubJdbcTemplate();
        JdbcTideHistoryRepository repository = new JdbcTideHistoryRepository(jdbc);

        boolean applied = repository.record(frame(), LocalDate.of(2026, 12, 26), "S3");

        assertTrue(applied);
        assertEquals(2, jdbc.sql.size());
        assertTrue(jdbc.sql.get(0).contains("INSERT IGNORE INTO consumed_event"));
        assertTrue(jdbc.sql.get(1).contains("INSERT INTO room_tide_daily"));
        assertTrue(jdbc.sql.get(1).contains("decidable_seats_total = decidable_seats_total + VALUES(decidable_seats_total)"));
        Object[] upsertArgs = jdbc.args.get(1);
        assertEquals(ROOM, upsertArgs[0]);
        assertEquals("S3", upsertArgs[1]);
        assertEquals(LocalDate.of(2026, 12, 26), upsertArgs[2]);
        assertEquals(50, upsertArgs[3]);
        assertEquals(10, upsertArgs[4]);
        assertEquals(18, upsertArgs[5]);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listRoomHistoryQueriesLookbackWindowAndMapsAverages() throws Exception {
        StubJdbcTemplate jdbc = new StubJdbcTemplate();
        JdbcTideHistoryRepository repository = new JdbcTideHistoryRepository(jdbc);
        ResultSet rs = mock(ResultSet.class);
        when(rs.getDate("stat_date")).thenReturn(java.sql.Date.valueOf(LocalDate.of(2026, 12, 25)));
        when(rs.getBoolean("room_available")).thenReturn(true);
        when(rs.getInt("decidable_seats")).thenReturn(60);
        when(rs.getInt("unknown_seats")).thenReturn(2);
        when(rs.getInt("recommendable_free")).thenReturn(18);
        jdbc.mapperRows = List.of(rs);

        List<RoomTideSample> rows = repository.listRoomHistory(
                ROOM, LocalDate.of(2026, 12, 27), "S3", 30);

        assertEquals(1, rows.size());
        assertEquals(LocalDate.of(2026, 12, 25), rows.get(0).date());
        assertTrue(rows.get(0).roomAvailable());
        assertEquals(60, rows.get(0).decidableSeats());
        assertEquals(2, rows.get(0).unknownSeats());
        assertEquals(18, rows.get(0).recommendableFree());
        assertTrue(jdbc.sql.get(0).contains("stat_date < ?"));
        assertTrue(jdbc.sql.get(0).contains("stat_date >= ?"));
        assertEquals(4, jdbc.args.get(0).length);
        assertEquals(ROOM, jdbc.args.get(0)[0]);
        assertEquals("S3", jdbc.args.get(0)[1]);
        assertEquals(LocalDate.of(2026, 12, 27), jdbc.args.get(0)[2]);
        assertEquals(LocalDate.of(2026, 11, 27), jdbc.args.get(0)[3]);
    }

    private static TideFrameSample frame() {
        return new TideFrameSample(
                "550e8400-e29b-41d4-a716-000000000003",
                "a42f92b0-9d71-4bd4-82e4-8d3417340321",
                ROOM, "CAM1", "11", 2, 3,
                Instant.parse("2026-12-26T02:30:01Z"), CAPTURE,
                50, 10, 18);
    }

    private static final class StubJdbcTemplate extends JdbcTemplate {
        private final List<String> sql = new ArrayList<>();
        private final List<Object[]> args = new ArrayList<>();
        private int consumedResult = 1;
        private List<ResultSet> mapperRows = List.of();

        @Override
        public int update(String sql, Object... args) {
            this.sql.add(sql);
            this.args.add(args);
            return sql.contains("INSERT IGNORE") ? consumedResult : 1;
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            this.sql.add(sql);
            this.args.add(args);
            List<T> result = new ArrayList<>();
            for (ResultSet rs : mapperRows) {
                try {
                    result.add(rowMapper.mapRow(rs, result.size()));
                } catch (java.sql.SQLException ex) {
                    throw new IllegalStateException(ex);
                }
            }
            return result;
        }
    }
}