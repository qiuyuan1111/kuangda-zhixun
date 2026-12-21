package cn.edu.cumt.seatmap;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.SseStreamTransport;
import cn.edu.cumt.seatmap.api.StreamController;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.assertThat;

class SeatMapConfigurationTest {
    @Test
    void streamBeansWireWithoutAmbiguousExecutorInjectionAndCloseCleanly() {
        var context = new AnnotationConfigApplicationContext();
        try {
            context.setEnvironment(new MockEnvironment()
                    .withProperty("seatmap.feedback-context-key",
                            java.util.Base64.getEncoder().encodeToString(new byte[32]))
                    .withProperty("seatmap.kafka.error-handler-enabled", "false"));
            var dataSource = new DriverManagerDataSource("jdbc:h2:mem:config_" + UUID.randomUUID().toString()
                    .replace("-", "") + ";DB_CLOSE_DELAY=-1", "sa", "");
            var beans = context.getBeanFactory();
            beans.registerSingleton("clock", Clock.fixed(Instant.parse("2026-12-16T02:10:00Z"), ZoneOffset.UTC));
            beans.registerSingleton("dataSource", dataSource);
            beans.registerSingleton("redis", new StringRedisTemplate());
            beans.registerSingleton("resource", new ResourceEligibilityClient(URI.create("http://127.0.0.1:1"),
                    Duration.ofMillis(50), () -> "service-token"));
            beans.registerSingleton("identities", (DetailController.IdentityResolver) (principal, roomId) -> null);
            context.register(SeatMapConfiguration.class);
            context.refresh();

            assertThat(context.getBean(StreamController.class)).isNotNull();
            assertThat(context.getBean(SeatStreamService.class)).isNotNull();
            assertThat(context.getBean(SseStreamTransport.class)).isNotNull();
            Object scheduler = context.getBean("seatStreamScheduler");
            Object writers = context.getBean("seatStreamWriters");
            Object polls = context.getBean("seatStreamPolls");
            assertThat(scheduler).isInstanceOf(ScheduledExecutorService.class);
            assertThat(writers).isInstanceOf(ExecutorService.class);
            assertThat(polls).isInstanceOf(ExecutorService.class);
            assertThat(scheduler).isNotSameAs(writers);
            assertThat(writers).isNotSameAs(polls);
            assertThat(scheduler).isNotSameAs(polls);
        } finally {
            context.close();
        }
        assertThat(context.isActive()).isFalse();
    }
}
