package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.domain.port.TideHistoryRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TideHistoryAggregationServiceTest {

    private static final String ROOM = "B2-B204";
    private static final String TRACE = "a42f92b0-9d71-4bd4-82e4-8d3417340321";

    @Test
    void eligibleInSlotFrameIsAggregatedUnderLocalDateAndTeachingSlot() {
        FakeResource resource = new FakeResource();
        FakeRepository repository = new FakeRepository();
        TideHistoryAggregationService service = new TideHistoryAggregationService(resource, repository);

        boolean accepted = service.accept(frame("2026-12-26T10:30:00+08:00"));

        assertTrue(accepted);
        assertEquals(1, repository.records.size());
        Recorded recorded = repository.records.get(0);
        assertEquals(LocalDate.of(2026, 12, 26), recorded.date());
        assertEquals("S3", recorded.slot());
        assertEquals(ROOM, recorded.frame().roomId());
    }

    @Test
    void frameOutsideTeachingWindowIsIgnored() {
        FakeResource resource = new FakeResource();
        FakeRepository repository = new FakeRepository();
        TideHistoryAggregationService service = new TideHistoryAggregationService(resource, repository);

        assertFalse(service.accept(frame("2026-12-26T13:00:00+08:00")));
        assertTrue(repository.records.isEmpty());
    }

    @Test
    void unavailableRoomIsNotCounted() {
        FakeResource resource = new FakeResource();
        resource.eligibility = "UNAVAILABLE";
        FakeRepository repository = new FakeRepository();
        TideHistoryAggregationService service = new TideHistoryAggregationService(resource, repository);

        assertFalse(service.accept(frame("2026-12-26T10:30:00+08:00")));
        assertTrue(repository.records.isEmpty());
    }

    @Test
    void unknownOnlyFrameIsNotCounted() {
        FakeResource resource = new FakeResource();
        FakeRepository repository = new FakeRepository();
        TideHistoryAggregationService service = new TideHistoryAggregationService(resource, repository);
        TideFrameSample unknownOnly = new TideFrameSample(
                "550e8400-e29b-41d4-a716-000000000003", TRACE, ROOM, "CAM1", "1",
                1, 1, Instant.parse("2026-12-26T02:30:01Z"), Instant.parse("2026-12-26T02:30:00Z"),
                0, 5, 0);

        assertFalse(service.accept(unknownOnly));
        assertTrue(repository.records.isEmpty());
    }

    @Test
    void duplicateEventIsReportedAsNotApplied() {
        FakeResource resource = new FakeResource();
        FakeRepository repository = new FakeRepository();
        repository.nextResult = false;
        TideHistoryAggregationService service = new TideHistoryAggregationService(resource, repository);

        assertFalse(service.accept(frame("2026-12-26T10:30:00+08:00")));
    }

    private static TideFrameSample frame(String captureTime) {
        return new TideFrameSample(
                "550e8400-e29b-41d4-a716-000000000003", TRACE, ROOM, "CAM1", "1",
                1, 3, Instant.parse("2026-12-26T02:30:01Z"), Instant.parse(captureTime),
                50, 10, 18);
    }

    private record Recorded(TideFrameSample frame, LocalDate date, String slot) {
    }

    private static final class FakeRepository implements TideHistoryRepository {
        private final List<Recorded> records = new ArrayList<>();
        private boolean nextResult = true;

        @Override
        public boolean record(TideFrameSample frame, LocalDate date, String slot) {
            if (!nextResult) {
                return false;
            }
            records.add(new Recorded(frame, date, slot));
            return true;
        }

        @Override
        public List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot, int lookbackDays) {
            return List.of();
        }
    }

    private static final class FakeResource implements ResourceQueryPort {
        private String eligibility = "AVAILABLE";

        @Override
        public EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<BuildingBrief> listBuildings(String traceId) {
            return List.of();
        }

        @Override
        public Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId) {
            return Optional.empty();
        }

        @Override
        public OpeningSlotMapping getOpeningSlotMapping(String traceId) {
            return OpeningSlotMapping.defaults();
        }

        @Override
        public Optional<RoomEligibility> getRoomEligibility(String roomId, LocalDate date, String slot, String traceId) {
            return Optional.of(new RoomEligibility(roomId, "B2", "博二", 2, "204", "CLASSROOM",
                    eligibility, eligibility, false, "v1", "r1", null, null));
        }
    }
}