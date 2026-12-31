package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.MutableClock;
import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidInfo;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidType;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import cn.edu.cumt.seatmap.application.PageSnapshot.SeatState;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatStreamService.Current;
import cn.edu.cumt.seatmap.application.SeatStreamService.Denial;
import cn.edu.cumt.seatmap.application.SeatStreamService.LayoutChanged;
import cn.edu.cumt.seatmap.application.SeatStreamService.LayoutMissing;
import cn.edu.cumt.seatmap.application.SeatStreamService.LayoutState;
import cn.edu.cumt.seatmap.application.SeatStreamService.Lookup;
import cn.edu.cumt.seatmap.application.SeatStreamService.OpenResult;
import cn.edu.cumt.seatmap.application.SeatStreamService.Opened;
import cn.edu.cumt.seatmap.application.SeatStreamService.StreamPage;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeatStreamServiceTest {
    private static final Instant OPENED = Instant.parse("2026-12-16T02:10:00Z");
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-ref", true);
    private static final Map<String, String> ONE_SEAT = Map.of("k_a", "pos-a");
    private static final RoomEligibility ELIGIBLE = eligible("AVAILABLE", null, "notice-1", "rule-1",
            OPENED.minusSeconds(600), OPENED.plusSeconds(2 * 3600));

    private MutableClock clock;
    private FakePages pages;
    private FakeProjection projection;
    private FakeEligibility eligibility;
    private FakeAudit audit;
    private SeatStreamService service;
    private StreamPage page;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(OPENED);
        pages = new FakePages();
        projection = new FakeProjection();
        eligibility = new FakeEligibility();
        audit = new FakeAudit();
        service = new SeatStreamService(eligibility, pages, projection, audit, clock, Duration.ofSeconds(2));
        baseline();
    }

    private void baseline() {
        clock.set(OPENED);
        pages.calls = 0;
        pages.failure = null;
        projection.calls = 0;
        projection.failure = null;
        eligibility.calls = 0;
        eligibility.failure = null;
        eligibility.result = Optional.of(ELIGIBLE);
        audit.denials.clear();
        audit.closed.clear();
        var snapshot = snapshot(Source.LIVE, OPENED, null, Map.of("k_a", seat(DisplayState.FREE, false)));
        page = new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2, ONE_SEAT, snapshot);
        pages.lookup = new SeatStreamService.Found(page);
        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, false)));
    }

    private SeatStreamService.Session open() {
        OpenResult result = service.open(STUDENT, "R1", "pg-1", TRACE);
        assertThat(result).isInstanceOf(Opened.class);
        return ((Opened) result).session();
    }

    private Denial denied(Caller caller, String roomId, String pageId) {
        OpenResult result = service.open(caller, roomId, pageId, TRACE);
        assertThat(result).isInstanceOf(SeatStreamService.Denied.class);
        return ((SeatStreamService.Denied) result).denial();
    }

    @Test
    void rejectsUnauthenticatedAndForbiddenBeforeTouchingDependencies() {
        assertThat(denied(null, "R1", "pg-1")).isEqualTo(Denial.UNAUTHENTICATED);
        assertThat(denied(new Caller(" ", "op", "sess", true), "R1", "pg-1")).isEqualTo(Denial.UNAUTHENTICATED);
        assertThat(denied(new Caller("STUDENT", null, "sess", true), "R1", "pg-1"))
                .isEqualTo(Denial.UNAUTHENTICATED);
        assertThat(denied(new Caller("STUDENT", "op", "", true), "R1", "pg-1"))
                .isEqualTo(Denial.UNAUTHENTICATED);
        assertThat(denied(new Caller("ADMIN", "op", "sess", true), "R1", "pg-1")).isEqualTo(Denial.FORBIDDEN);
        assertThat(denied(new Caller("STUDENT", "op", "sess", false), "R1", "pg-1"))
                .isEqualTo(Denial.FORBIDDEN);
        assertThat(pages.calls).isZero();
        assertThat(eligibility.calls).isZero();
        assertThat(projection.calls).isZero();
        assertThat(audit.denials).hasSize(6);
        var first = audit.denials.getFirst();
        assertThat(first.traceId()).isEqualTo(TRACE);
        assertThat(first.caller()).isNull();
        assertThat(first.roomId()).isEqualTo("R1");
        assertThat(first.denial()).isEqualTo(Denial.UNAUTHENTICATED);
        assertThat(first.occurredAt()).isEqualTo(OPENED);
        assertThat(audit.denials.get(3).denial().code).isEqualTo(40101);
        assertThat(audit.denials.get(4).caller()).isNotNull();
        assertThat(audit.denials.get(4).denial().code).isEqualTo(40301);

        assertThatThrownBy(() -> service.open(STUDENT, " ", "pg-1", TRACE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.open(STUDENT, "R1", " ", TRACE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.open(STUDENT, "R1", "pg-1", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsPageLookupAndEligibilityProblemsWithDistinctDenials() {
        pages.lookup = new SeatStreamService.Foreign();
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.FORBIDDEN);
        assertThat(eligibility.calls).isZero();

        pages.lookup = new SeatStreamService.Missing();
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.PAGE_CONFLICT);

        pages.failure = new DataAccessResourceFailureException("redis down");
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.DEPENDENCY_UNAVAILABLE);
        pages.failure = null;
        pages.lookup = new SeatStreamService.Found(page);

        eligibility.result = Optional.empty();
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.ROOM_UNAVAILABLE);
        eligibility.result = Optional.of(eligible("UNAVAILABLE", null, "notice-1", "rule-1",
                OPENED.minusSeconds(600), OPENED.plusSeconds(3600)));
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.ROOM_UNAVAILABLE);
        eligibility.result = Optional.of(eligible("AVAILABLE", "CLOSED", "notice-1", "rule-1",
                OPENED.minusSeconds(600), OPENED.plusSeconds(3600)));
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.ROOM_UNAVAILABLE);
        eligibility.result = Optional.of(eligible("AVAILABLE", null, "notice-2", "rule-1",
                OPENED.minusSeconds(600), OPENED.plusSeconds(3600)));
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.PAGE_CONFLICT);
        eligibility.result = Optional.of(eligible("AVAILABLE", null, "notice-1", "rule-2",
                OPENED.minusSeconds(600), OPENED.plusSeconds(3600)));
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.PAGE_CONFLICT);

        eligibility.result = Optional.of(ELIGIBLE);
        eligibility.failure = new DataAccessResourceFailureException("A down");
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.DEPENDENCY_UNAVAILABLE);
        assertThat(eligibility.calls).isEqualTo(6);
        assertThat(projection.calls).isZero();
        assertThat(audit.denials).extracting(FakeAudit.Recorded::denial).containsExactly(
                Denial.FORBIDDEN, Denial.PAGE_CONFLICT, Denial.DEPENDENCY_UNAVAILABLE,
                Denial.ROOM_UNAVAILABLE, Denial.ROOM_UNAVAILABLE, Denial.ROOM_UNAVAILABLE,
                Denial.PAGE_CONFLICT, Denial.PAGE_CONFLICT, Denial.DEPENDENCY_UNAVAILABLE);
        assertThat(audit.denials).extracting(record -> record.denial().code).containsExactly(
                40301, 40901, 50301, 40302, 40302, 40302, 40901, 40901, 50301);
        assertThat(audit.denials).allMatch(record -> record.traceId().equals(TRACE)
                && record.roomId().equals("R1") && record.occurredAt().equals(OPENED)
                && record.caller() != null && record.caller().operatorRef().equals("student-ref"));
    }

    @Test
    void rejectsMissingChangedOrUncoveredLayoutProjection() {
        projection.current = new LayoutMissing();
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.LAYOUT_NOT_FOUND);

        projection.current = new LayoutChanged(3);
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.LAYOUT_CONFLICT);

        projection.current = new LayoutState(2, Map.of("pos-other", free(OPENED, false)));
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.PAGE_CONFLICT);

        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, false),
                "pos-extra", free(OPENED, false)));
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.PAGE_CONFLICT);

        projection.current = new LayoutState(3, Map.of("pos-a", free(OPENED, false)));
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.LAYOUT_CONFLICT);

        projection.failure = new DataAccessResourceFailureException("D down");
        assertThat(denied(STUDENT, "R1", "pg-1")).isEqualTo(Denial.DEPENDENCY_UNAVAILABLE);

        assertThat(audit.denials).extracting(FakeAudit.Recorded::denial).containsExactly(
                Denial.LAYOUT_NOT_FOUND, Denial.LAYOUT_CONFLICT, Denial.PAGE_CONFLICT,
                Denial.PAGE_CONFLICT, Denial.LAYOUT_CONFLICT, Denial.DEPENDENCY_UNAVAILABLE);
        assertThat(audit.denials).extracting(record -> record.denial().code).containsExactly(
                40401, 40901, 40901, 40901, 40901, 50301);
    }

    @Test
    void firstPollMatchesSnapshotAndOnlyChangedSeatsAreEmitted() {
        var positions = new LinkedHashMap<String, String>();
        positions.put("k_a", "pos-a");
        positions.put("k_b", "pos-b");
        positions.put("k_c", "pos-c");
        var snapshot = snapshot(Source.LIVE, OPENED, null, Map.of(
                "k_a", seat(DisplayState.FREE, false),
                "k_b", seat(DisplayState.FREE, false),
                "k_c", seat(DisplayState.FREE, false)));
        page = new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2, positions, snapshot);
        pages.lookup = new SeatStreamService.Found(page);
        projection.current = new LayoutState(2, Map.of(
                "pos-a", free(OPENED, false),
                "pos-b", free(OPENED, false),
                "pos-c", free(OPENED, false)));
        var session = open();
        assertThat(session.validTo()).isEqualTo(ELIGIBLE.validTo().toInstant());
        assertThat(session.finished()).isFalse();
        assertThat(session.poll(OPENED)).isEmpty();

        projection.current = new LayoutState(2, Map.of(
                "pos-a", new SeatObservation(SeatObservation.State.OCCUPIED, "LIVE", OPENED.plusSeconds(1),
                        true, null, null, false),
                "pos-b", free(OPENED.plusSeconds(1), false),
                "pos-c", free(OPENED.plusSeconds(1), false)));
        var events = session.poll(OPENED.plusSeconds(1));
        assertThat(events).containsExactly(new StreamEvent.State(2, Source.LIVE,
                OPENED.plusSeconds(1).atOffset(ZoneOffset.UTC),
                List.of(new StreamEvent.SeatState("k_a", DisplayState.OCCUPIED))));
        assertThat(session.poll(OPENED.plusSeconds(1))).isEmpty();
    }

    @Test
    void emitsStateAndRestrictionDeltaAndTimeOnlyUpdateWithoutRegression() {
        var session = open();
        assertThat(session.poll(OPENED)).isEmpty();

        projection.current = new LayoutState(2, Map.of("pos-a",
                new SeatObservation(SeatObservation.State.OCCUPIED, "LIVE", OPENED.plusSeconds(1),
                        true, null, null, true)));
        var events = session.poll(OPENED.plusSeconds(1));
        assertThat(events).containsExactly(
                new StreamEvent.State(2, Source.LIVE, OPENED.plusSeconds(1).atOffset(ZoneOffset.UTC),
                        List.of(new StreamEvent.SeatState("k_a", DisplayState.OCCUPIED))),
                new StreamEvent.Restriction(2, "k_a", true));
        assertThat(session.poll(OPENED.plusSeconds(1))).isEmpty();

        projection.current = new LayoutState(2, Map.of("pos-a",
                new SeatObservation(SeatObservation.State.OCCUPIED, "LIVE", OPENED.plusSeconds(2),
                        true, null, null, true)));
        var timeOnly = session.poll(OPENED.plusSeconds(2));
        assertThat(timeOnly).containsExactly(new StreamEvent.State(2, Source.LIVE,
                OPENED.plusSeconds(2).atOffset(ZoneOffset.UTC), List.of()));

        projection.current = new LayoutState(2, Map.of("pos-a",
                new SeatObservation(SeatObservation.State.OCCUPIED, "LIVE", OPENED.plusSeconds(1),
                        true, null, null, true)));
        assertThat(session.poll(OPENED.plusSeconds(2))).isEmpty();
        assertThat(pages.calls).isEqualTo(2);
        assertThat(eligibility.calls).isEqualTo(2);
    }

    @Test
    void expiryBoundaryKeepsSeatValidAtLimitThenInvalidatesWithinOneTick() {
        var session = open();
        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, false)));
        assertThat(session.poll(OPENED.plusSeconds(90))).isEmpty();

        var expired = session.poll(OPENED.plusSeconds(90).plusMillis(1));
        assertThat(expired).containsExactly(new StreamEvent.Invalid(2,
                new InvalidInfo(InvalidType.STALE, OPENED.plusSeconds(90).atOffset(ZoneOffset.UTC)),
                List.of("k_a")));
        assertThat(session.poll(OPENED.plusSeconds(90).plusMillis(1))).isEmpty();

        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED.plusSeconds(91), false)));
        var recovered = session.poll(OPENED.plusSeconds(91));
        assertThat(recovered).containsExactly(new StreamEvent.State(2, Source.LIVE,
                OPENED.plusSeconds(91).atOffset(ZoneOffset.UTC),
                List.of(new StreamEvent.SeatState("k_a", DisplayState.FREE))));
        assertThat(session.poll(OPENED.plusSeconds(91))).isEmpty();
    }

    @Test
    void invalidSignalsAffectOnlyRelatedSeatsAndRecoveryNeedsNewValidFrame() {
        var positions = new LinkedHashMap<String, String>();
        positions.put("k_a", "pos-a");
        positions.put("k_b", "pos-b");
        var snapshot = snapshot(Source.LIVE, OPENED, null, Map.of(
                "k_a", seat(DisplayState.FREE, false),
                "k_b", seat(DisplayState.FREE, false)));
        page = new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2, positions, snapshot);
        pages.lookup = new SeatStreamService.Found(page);
        projection.current = new LayoutState(2, Map.of(
                "pos-a", free(OPENED, false), "pos-b", free(OPENED, false)));
        var session = open();
        var untouched = free(OPENED, false);

        projection.current = new LayoutState(2, Map.of(
                "pos-a", new SeatObservation(SeatObservation.State.FREE, "LIVE", OPENED,
                        true, "PAUSED", OPENED.plusSeconds(1), false),
                "pos-b", untouched));
        assertThat(session.poll(OPENED.plusSeconds(1))).containsExactly(new StreamEvent.Invalid(2,
                new InvalidInfo(InvalidType.PAUSED, OPENED.plusSeconds(1).atOffset(ZoneOffset.UTC)),
                List.of("k_a")));

        projection.current = new LayoutState(2, Map.of(
                "pos-a", new SeatObservation(SeatObservation.State.FREE, "LIVE", OPENED,
                        true, "STREAM_LOST", OPENED.plusSeconds(2), false),
                "pos-b", untouched));
        assertThat(session.poll(OPENED.plusSeconds(2))).containsExactly(new StreamEvent.Invalid(2,
                new InvalidInfo(InvalidType.STREAM_LOST, OPENED.plusSeconds(2).atOffset(ZoneOffset.UTC)),
                List.of("k_a")));

        projection.current = new LayoutState(2, Map.of(
                "pos-a", new SeatObservation(SeatObservation.State.FREE, "LIVE", OPENED,
                        true, null, OPENED.plusSeconds(3), false),
                "pos-b", untouched));
        assertThat(session.poll(OPENED.plusSeconds(3))).isEmpty();

        projection.current = new LayoutState(2, Map.of(
                "pos-a", new SeatObservation(SeatObservation.State.FREE, "LIVE", OPENED.plusSeconds(4),
                        true, null, OPENED.plusSeconds(3), false),
                "pos-b", untouched));
        assertThat(session.poll(OPENED.plusSeconds(4))).containsExactly(new StreamEvent.State(2, Source.LIVE,
                OPENED.plusSeconds(4).atOffset(ZoneOffset.UTC),
                List.of(new StreamEvent.SeatState("k_a", DisplayState.FREE))));
        assertThat(session.poll(OPENED.plusSeconds(4))).isEmpty();
    }

    @Test
    void invalidFrameFlagMovesSeatToUnconfirmedThroughStateEvent() {
        var session = open();
        projection.current = new LayoutState(2, Map.of("pos-a",
                new SeatObservation(SeatObservation.State.UNCONFIRMED, "LIVE", OPENED,
                        false, null, null, false)));
        var events = session.poll(OPENED.plusMillis(100));
        assertThat(events).containsExactly(new StreamEvent.State(2, Source.LIVE,
                OPENED.atOffset(ZoneOffset.UTC),
                List.of(new StreamEvent.SeatState("k_a", DisplayState.UNCONFIRMED))));
    }

    @Test
    void snapshotInvalidCauseSeedsStateAndAvoidsDuplicateOnFirstPoll() {
        var invalid = new InvalidInfo(InvalidType.STREAM_LOST, OPENED.plusSeconds(1).atOffset(ZoneOffset.UTC));
        var snapshot = snapshot(Source.LIVE, OPENED, invalid,
                Map.of("k_a", seat(DisplayState.UNCONFIRMED, false)));
        page = new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2, ONE_SEAT, snapshot);
        pages.lookup = new SeatStreamService.Found(page);
        projection.current = new LayoutState(2, Map.of("pos-a",
                new SeatObservation(SeatObservation.State.FREE, "LIVE", OPENED,
                        true, "STREAM_LOST", OPENED.plusSeconds(1), false)));
        clock.set(OPENED.plusSeconds(2));
        var session = open();
        assertThat(session.poll(OPENED.plusSeconds(2))).isEmpty();
    }

    @Test
    void restrictionTransitionsKeepObservationAndOmitUnknownValue() {
        var session = open();
        assertThat(session.poll(OPENED)).isEmpty();

        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, true)));
        assertThat(session.poll(OPENED)).containsExactly(new StreamEvent.Restriction(2, "k_a", true));

        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, null)));
        var pending = session.poll(OPENED);
        assertThat(pending).containsExactly(new StreamEvent.Restriction(2, "k_a", null));
        assertThat(((StreamEvent.Restriction) pending.getFirst()).restricted()).isNull();

        projection.current = new LayoutState(2, Map.of("pos-a", free(OPENED, false)));
        assertThat(session.poll(OPENED)).containsExactly(new StreamEvent.Restriction(2, "k_a", false));

        projection.current = new LayoutState(2, Map.of("pos-a",
                new SeatObservation(SeatObservation.State.OCCUPIED, "LIVE", OPENED.plusSeconds(1),
                        true, null, null, null)));
        assertThat(session.poll(OPENED.plusSeconds(1))).containsExactly(
                new StreamEvent.State(2, Source.LIVE, OPENED.plusSeconds(1).atOffset(ZoneOffset.UTC),
                        List.of(new StreamEvent.SeatState("k_a", DisplayState.OCCUPIED))),
                new StreamEvent.Restriction(2, "k_a", null));
    }

    @Test
    void layoutChangeEmitsLayoutEventAndStopsSession() {
        var session = open();
        projection.current = new LayoutChanged(3);
        assertThat(session.poll(OPENED)).containsExactly(new StreamEvent.Layout(3));
        assertThat(session.finished()).isTrue();
        assertThat(session.poll(OPENED)).isEmpty();
        assertThat(audit.closed).isEmpty();
    }

    @Test
    void layoutMissingMismatchOrDependencyFailureEndsWithoutEvents() {
        var session = open();
        projection.current = new LayoutMissing();
        assertThat(session.poll(OPENED)).isEmpty();
        assertThat(session.finished()).isTrue();
        assertThat(audit.closed).isEmpty();

        baseline();
        session = open();
        projection.current = new LayoutState(2, Map.of("pos-other", free(OPENED, false)));
        assertThat(session.poll(OPENED)).isEmpty();
        assertThat(session.finished()).isTrue();

        baseline();
        session = open();
        projection.current = new LayoutState(3, Map.of("pos-a", free(OPENED, false)));
        assertThat(session.poll(OPENED)).isEmpty();
        assertThat(session.finished()).isTrue();

        baseline();
        session = open();
        projection.failure = new DataAccessResourceFailureException("D down");
        assertThat(session.poll(OPENED)).isEmpty();
        assertThat(session.finished()).isTrue();
        assertThat(audit.closed).isEmpty();
    }

    @Test
    void slotEndClosesOnceWithAudit() {
        var shortSlot = eligible("AVAILABLE", null, "notice-1", "rule-1",
                OPENED.minusSeconds(600), OPENED.plusSeconds(10));
        eligibility.result = Optional.of(shortSlot);
        var session = open();
        Instant end = OPENED.plusSeconds(10);
        assertThat(session.poll(end)).containsExactly(new StreamEvent.Closed(40302, "教室当前不可用"));
        assertThat(session.finished()).isTrue();
        assertThat(audit.closed).hasSize(1);
        var closed = audit.closed.getFirst();
        assertThat(closed.traceId()).isEqualTo(TRACE);
        assertThat(closed.caller()).isEqualTo(STUDENT);
        assertThat(closed.roomId()).isEqualTo("R1");
        assertThat(closed.layoutVersion()).isEqualTo(2);
        assertThat(closed.reason()).isEqualTo("SLOT_ENDED");
        assertThat(closed.occurredAt()).isEqualTo(end);
        assertThat(session.poll(end.plusSeconds(1))).isEmpty();
        assertThat(audit.closed).hasSize(1);
    }

    @Test
    void recheckRevocationForeignAndBindingChangesCloseSession() {
        var changed = new SeatStreamService.Found(new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-2",
                "rule-1", 2, ONE_SEAT, page.snapshot()));
        for (Lookup revoked : List.of(new SeatStreamService.Missing(), new SeatStreamService.Foreign(), changed)) {
            baseline();
            var session = open();
            assertThat(session.poll(OPENED.plusSeconds(1))).isEmpty();
            int projectionsBefore = projection.calls;
            pages.lookup = revoked;
            assertThat(session.poll(OPENED.plusSeconds(2)))
                    .containsExactly(new StreamEvent.Closed(40302, "教室当前不可用"));
            assertThat(projection.calls).isEqualTo(projectionsBefore);
            assertThat(session.finished()).isTrue();
            assertThat(audit.closed).hasSize(1);
            assertThat(audit.closed.getFirst().reason()).isEqualTo("PAGE_REVOKED");
            assertThat(audit.closed.getFirst().layoutVersion()).isEqualTo(2);
        }
    }

    @Test
    void eligibilityChangeForcesRecheckBeforePeriodicDeadline() {
        var revision = new java.util.concurrent.atomic.AtomicLong();
        service = new SeatStreamService(eligibility, pages, projection, audit, clock, Duration.ofSeconds(2),
                slot -> revision.get());
        var session = open();
        eligibility.result = Optional.empty();
        session.poll(OPENED.plusMillis(200));
        assertThat(eligibility.calls).isOne();
        revision.incrementAndGet();
        assertThat(session.poll(OPENED.plusMillis(400)))
                .containsExactly(new StreamEvent.Closed(40302, "教室当前不可用"));
        assertThat(eligibility.calls).isEqualTo(2);
        assertThat(audit.closed.getFirst().reason()).isEqualTo("ROOM_UNAVAILABLE");
    }

    @Test
    void recheckEligibilityAndNoticeChangesCloseOrEndSilently() {
        baseline();
        var session = open();
        eligibility.result = Optional.empty();
        assertThat(session.poll(OPENED.plusSeconds(2)))
                .containsExactly(new StreamEvent.Closed(40302, "教室当前不可用"));
        assertThat(audit.closed).hasSize(1);
        assertThat(audit.closed.getFirst().reason()).isEqualTo("ROOM_UNAVAILABLE");

        baseline();
        session = open();
        eligibility.result = Optional.of(eligible("UNAVAILABLE", null, "notice-1", "rule-1",
                OPENED.minusSeconds(600), OPENED.plusSeconds(3600)));
        assertThat(session.poll(OPENED.plusSeconds(2)))
                .containsExactly(new StreamEvent.Closed(40302, "教室当前不可用"));
        assertThat(audit.closed).hasSize(1);
        assertThat(audit.closed.getFirst().reason()).isEqualTo("ROOM_UNAVAILABLE");

        baseline();
        session = open();
        eligibility.result = Optional.of(eligible("AVAILABLE", null, "notice-2", "rule-1",
                OPENED.minusSeconds(600), OPENED.plusSeconds(3600)));
        assertThat(session.poll(OPENED.plusSeconds(2)))
                .containsExactly(new StreamEvent.Closed(40302, "教室当前不可用"));
        assertThat(audit.closed).hasSize(1);
        assertThat(audit.closed.getFirst().reason()).isEqualTo("PAGE_STALE");

        baseline();
        session = open();
        eligibility.failure = new DataAccessResourceFailureException("A down");
        assertThat(session.poll(OPENED.plusSeconds(2))).isEmpty();
        assertThat(session.finished()).isTrue();
        assertThat(audit.closed).isEmpty();

        baseline();
        session = open();
        pages.failure = new DataAccessResourceFailureException("redis down");
        assertThat(session.poll(OPENED.plusSeconds(2))).isEmpty();
        assertThat(session.finished()).isTrue();
        assertThat(audit.closed).isEmpty();
    }

    @Test
    void successfulRecheckRefreshesNextAuthorizationWindow() {
        var session = open();
        assertThat(pages.calls).isOne();
        assertThat(eligibility.calls).isOne();
        assertThat(session.poll(OPENED.plusSeconds(1))).isEmpty();
        assertThat(pages.calls).isOne();
        assertThat(session.poll(OPENED.plusSeconds(2))).isEmpty();
        assertThat(pages.calls).isEqualTo(2);
        assertThat(eligibility.calls).isEqualTo(2);
        assertThat(session.poll(OPENED.plusSeconds(3))).isEmpty();
        assertThat(pages.calls).isEqualTo(2);
        assertThat(eligibility.calls).isEqualTo(2);
    }

    @Test
    void rejectsMalformedMappingRecordsAndConstruction() {
        var unmatched = snapshot(Source.LIVE, OPENED, null, Map.of("k_b", seat(DisplayState.FREE, false)));
        assertThatThrownBy(() -> new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2,
                ONE_SEAT, unmatched))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 0,
                ONE_SEAT, page.snapshot()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2,
                Map.of(), page.snapshot()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamPage(LocalDate.parse("2026-12-16"), "S3", "notice-1", "rule-1", 2,
                Map.of("k_a", "pos-a", "k_b", "pos-a"), snapshot(Source.LIVE, OPENED, null, Map.of(
                        "k_a", seat(DisplayState.FREE, false), "k_b", seat(DisplayState.FREE, false)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamPage(LocalDate.parse("2026-12-16"), "  ", "notice-1", "rule-1", 2,
                ONE_SEAT, page.snapshot()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LayoutChanged(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LayoutState(0, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LayoutState(2, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LayoutState(2, Map.of("pos-a", free(OPENED, false), " ", free(OPENED, false))))
                .isInstanceOf(IllegalArgumentException.class);
        var withNull = new LinkedHashMap<String, SeatObservation>();
        withNull.put("pos-a", free(OPENED, false));
        withNull.put("pos-b", null);
        assertThatThrownBy(() -> new LayoutState(2, withNull)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SeatStreamService(null, pages, projection, audit, clock, Duration.ofSeconds(2)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new SeatStreamService(eligibility, pages, projection, audit, clock, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SeatStreamService.Found(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SeatStreamService.Denied(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Opened(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static RoomEligibility eligible(String eligibility, String reason, String notice, String rule,
                                            Instant validFrom, Instant validTo) {
        return new RoomEligibility("R1", LocalDate.parse("2026-12-16"), "S3", "3-4", eligibility, reason,
                notice, rule, validFrom.atOffset(ZoneOffset.UTC), validTo.atOffset(ZoneOffset.UTC));
    }

    private static PageSnapshot snapshot(Source source, Instant latest, InvalidInfo invalid,
                                         Map<String, SeatState> seats) {
        return new PageSnapshot(source, latest == null ? null : latest.atOffset(ZoneOffset.UTC), invalid, seats);
    }

    private static SeatState seat(DisplayState state, Boolean restricted) {
        return new SeatState(state, restricted);
    }

    private static SeatObservation free(Instant lastValid, Boolean restricted) {
        return new SeatObservation(SeatObservation.State.FREE, "LIVE", lastValid, true, null, null, restricted);
    }

    private static final class FakePages implements SeatStreamService.Pages {
        Lookup lookup;
        RuntimeException failure;
        int calls;

        @Override
        public Lookup findStream(Caller caller, String roomId, String pageId) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return lookup;
        }
    }

    private static final class FakeProjection implements SeatStreamService.Projection {
        Current current;
        RuntimeException failure;
        int calls;

        @Override
        public Current read(String roomId, long pageVersion) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return current;
        }
    }

    private static final class FakeEligibility implements SeatMapQuery.EligibilityPort {
        Optional<RoomEligibility> result = Optional.empty();
        RuntimeException failure;
        int calls;

        @Override
        public Optional<RoomEligibility> lookup(RoomSlot requested, UUID traceId) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }

    private static final class FakeAudit implements SeatStreamService.Audit {
        record Recorded(UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt) {}

        record ClosedRecord(UUID traceId, Caller caller, String roomId, long layoutVersion, String reason,
                            Instant occurredAt) {}

        final List<Recorded> denials = new ArrayList<>();
        final List<ClosedRecord> closed = new ArrayList<>();

        @Override
        public void record(UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt) {
            denials.add(new Recorded(traceId, caller, roomId, denial, occurredAt));
        }

        @Override
        public void closed(UUID traceId, Caller caller, String roomId, long layoutVersion, String reason,
                           Instant occurredAt) {
            closed.add(new ClosedRecord(traceId, caller, roomId, layoutVersion, reason, occurredAt));
        }
    }
}
