package cn.edu.cumt.seatmap.agent;

import cn.edu.cumt.seatmap.SeatMapServiceApplication;
import cn.edu.cumt.seatmap.api.AgentToolController;
import cn.edu.cumt.seatmap.infrastructure.AgentToolsConfiguration;
import cn.edu.cumt.seatmap.infrastructure.SeatMapPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = SeatMapServiceApplication.class, properties = {
        "seatmap.agent-tools.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:agent_wiring;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.kafka.listener.auto-startup=false"
})
@AutoConfigureMockMvc
class AgentToolWiringTest {
    @Autowired
    private MockMvc mvc;

    @DynamicPropertySource
    static void isolatedKey(DynamicPropertyRegistry properties) {
        byte[] ephemeral = new byte[32];
        new SecureRandom().nextBytes(ephemeral);
        String sample = Base64.getEncoder().encodeToString(ephemeral);
        properties.add("seatmap.feedback-context-key", () -> sample);
    }

    @Test
    void noToolIsExposedWithoutExplicitOptIn() {
        new ApplicationContextRunner().withUserConfiguration(AgentToolsConfiguration.class)
                .run(context -> org.assertj.core.api.Assertions.assertThat(context)
                        .doesNotHaveBean(AgentToolController.class));
    }

    @Test
    void actualServiceExposesOnlyProtectedToolsWhenEnabled() throws Exception {
        for (String tool : Set.of("availability", "context", "seat-map")) {
            mvc.perform(get(AgentFixture.ROOT + "B2-B204/" + tool + "?date=2026-12-27&slot=S3"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(40101))
                    .andExpect(header().string("X-Reason-Code", "UNAUTHENTICATED"));
        }
    }

    @Test
    void serviceCStillCannotOpenStudentDetails() throws Exception {
        var caller = new SeatMapPrincipal("search", "SERVICE_C", "example-session", Set.of("B2-B204"));
        mvc.perform(get("/api/v1/seatmap/rooms/B2-B204?date=2026-12-27&slot=S3").principal(caller))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(40301));
    }
}
