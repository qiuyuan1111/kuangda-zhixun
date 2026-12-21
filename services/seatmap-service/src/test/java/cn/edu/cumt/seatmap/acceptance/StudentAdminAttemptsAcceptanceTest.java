package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.api.ReplayController;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.application.SeatMapReplay;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D-NFR-08-T1：学生账号越权访问非空闲详情与调用管理员历史回放必须被拒绝。 */
class StudentAdminAttemptsAcceptanceTest {
    private static final String DETAIL_PATH = "/api/v1/seatmap/rooms/{roomId}";
    private static final String REPLAY_PATH = "/api/v1/seatmap/rooms/{roomId}/replay";
    private static final String ROOM = "B2-E407";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S3";
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final SeatMapReplay.Caller REPLAY_STUDENT = new SeatMapReplay.Caller("STUDENT", "student-ref", true);
    private static final RoomEligibility CLOSED = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "5-6", "CLOSED", "ROOM_CLOSED", "NTC-20261216-E", "RULE-1",
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T14:00:00+08:00"));
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void tcD008T1StudentCannotAccessClosedDetailOrCallAdminReplay() throws Exception {
        var snapshotRead = new AtomicBoolean(false);
        var detailDenials = new ArrayList<Denial>();
        SeatMapQuery query = new SeatMapQuery(
                (RoomSlot requested, UUID traceId) -> Optional.of(CLOSED),
                (caller, eligible, recommendation, traceId) -> {
                    snapshotRead.set(true);
                    throw new AssertionError("资格未通过时不得读取布局");
                },
                (UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt) ->
                        detailDenials.add(denial),
                Clock.fixed(NOW, ZoneOffset.UTC));
        var replayAudits = new ArrayList<ReplayAudit>();
        SeatMapReplay replay = new SeatMapReplay(
                (roomId, at, traceId) -> {
                    throw new AssertionError("非管理员不得查询历史帧");
                },
                (roomId, version, traceId) -> {
                    throw new AssertionError("非管理员不得读取历史布局");
                },
                (traceId, caller, roomId, at, denial, layoutVersion, occurredAt) ->
                        replayAudits.add(new ReplayAudit(traceId, caller, roomId, denial, layoutVersion)),
                Clock.fixed(NOW, ZoneOffset.UTC));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new DetailController((principal, roomId) -> STUDENT, query),
                        new ReplayController((principal, roomId) -> REPLAY_STUDENT, replay))
                .setControllerAdvice(new DetailErrorAdvice()).build();

        var detail = mvc.perform(get(DETAIL_PATH, ROOM)
                        .param("date", DATE).param("slot", SLOT)
                        .header("X-Trace-Id", TRACE.toString()).principal(() -> "student"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-Trace-Id", TRACE.toString()))
                .andReturn();
        assertThat(detail.getResponse().getHeader("X-Page-Id")).isNull();
        JsonNode detailBody = JSON.readTree(new String(detail.getResponse().getContentAsByteArray(),
                StandardCharsets.UTF_8));
        assertThat(detailBody.path("code").intValue()).isEqualTo(40302);
        assertThat(detailBody.path("data").isNull()).isTrue();
        assertThat(snapshotRead.get()).isFalse();
        assertThat(detailDenials).containsExactly(Denial.ROOM_UNAVAILABLE);

        var replayResult = mvc.perform(get(REPLAY_PATH, ROOM)
                        .param("at", "2026-12-15T08:30:00+08:00")
                        .header("X-Trace-Id", TRACE.toString()).principal(() -> "student"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-Trace-Id", TRACE.toString()))
                .andReturn();
        assertThat(replayResult.getResponse().getHeader("X-Page-Id")).isNull();
        JsonNode replayBody = JSON.readTree(new String(replayResult.getResponse().getContentAsByteArray(),
                StandardCharsets.UTF_8));
        assertThat(replayBody.path("code").intValue()).isEqualTo(40301);
        assertThat(replayBody.path("data").isNull()).isTrue();
        assertThat(replayAudits).hasSize(1);
        assertThat(replayAudits.getFirst().denial()).isEqualTo(SeatMapReplay.Denial.FORBIDDEN);
        assertThat(replayAudits.getFirst().caller().role()).isEqualTo("STUDENT");
        assertThat(replayAudits.getFirst().roomId()).isEqualTo(ROOM);
        assertThat(replayAudits.getFirst().layoutVersion()).isNull();
    }

    private record ReplayAudit(UUID traceId, SeatMapReplay.Caller caller, String roomId,
                               SeatMapReplay.Denial denial, Long layoutVersion) {
    }
}
