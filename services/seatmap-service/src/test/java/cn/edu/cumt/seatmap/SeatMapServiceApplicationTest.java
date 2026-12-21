package cn.edu.cumt.seatmap;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.ReplayController;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapReplay;
import cn.edu.cumt.seatmap.infrastructure.MonitorHistoryClient;
import cn.edu.cumt.seatmap.infrastructure.MonitorStateClient;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import cn.edu.cumt.seatmap.infrastructure.RestrictionSnapshotsClient;
import cn.edu.cumt.seatmap.infrastructure.SeatMapEventConsumer;
import cn.edu.cumt.seatmap.infrastructure.SeatMapPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "seatmap.feedback-context-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "spring.datasource.url=jdbc:h2:mem:seatmap_boot_startup;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.kafka.listener.auto-startup=false",
        "seatmap.auth.tokens[test-student-token].operatorId=stu-001",
        "seatmap.auth.tokens[test-student-token].role=STUDENT",
        "seatmap.auth.tokens[test-student-token].sessionId=sess-001",
        "seatmap.auth.tokens[test-student-token].allowedRooms[0]=B2-A302"
})
@AutoConfigureMockMvc
class SeatMapServiceApplicationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private SeatMapAuthProperties authProperties;

    @Test
    void applicationContextWiresRuntimeBeansAndHealthEndpointIsUp() throws Exception {
        assertThat(context.getBean(Clock.class)).isNotNull();
        assertThat(context.getBean(ResourceEligibilityClient.class)).isNotNull();
        assertThat(context.getBean(MonitorStateClient.class)).isNotNull();
        assertThat(context.getBean(MonitorHistoryClient.class)).isNotNull();
        assertThat(context.getBean(RestrictionSnapshotsClient.class)).isNotNull();
        assertThat(context.getBean(DetailController.IdentityResolver.class)).isNotNull();
        assertThat(context.getBean(ReplayController.IdentityResolver.class)).isNotNull();
        assertThat(context.getBean(SeatMapEventConsumer.class)).isNotNull();

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void configuredTokenBindsIdentityWithRoomScopeAndFailsClosedForUnknownPrincipal() {
        assertThat(authProperties.getTokens()).containsKey("test-student-token");
        DetailController.IdentityResolver detail = context.getBean(DetailController.IdentityResolver.class);
        SeatMapPrincipal principal = new SeatMapPrincipal("stu-001", "STUDENT", "sess-001", Set.of("B2-A302"));

        Caller allowed = detail.resolve(principal, "B2-A302");
        assertThat(allowed).isEqualTo(new Caller("STUDENT", "stu-001", "sess-001", true));
        Caller deniedRoom = detail.resolve(principal, "B3-B101");
        assertThat(deniedRoom).isEqualTo(new Caller("STUDENT", "stu-001", "sess-001", false));
        assertThat(detail.resolve(null, "B2-A302")).isNull();
        assertThat(detail.resolve(() -> "anonymous", "B2-A302")).isNull();
        assertThat(detail.resolve(new SeatMapPrincipal("stu-001", "STUDENT", " ", Set.of("*")), "B2-A302"))
                .isNull();

        ReplayController.IdentityResolver replay = context.getBean(ReplayController.IdentityResolver.class);
        SeatMapReplay.Caller admin = replay.resolve(
                new SeatMapPrincipal("admin-001", "MONITOR_ADMIN", null, Set.of("*")), "B2-A302");
        assertThat(admin).isEqualTo(new SeatMapReplay.Caller("MONITOR_ADMIN", "admin-001", true));
        assertThat(replay.resolve(null, "B2-A302")).isNull();
    }
}
