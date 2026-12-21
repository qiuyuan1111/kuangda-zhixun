package cn.edu.cumt.seatmap;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.mock.env.MockEnvironment;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SeatMapConfigurationWiringTest {
    @Test
    void exposesCustomKafkaErrorHandlerBeanByDefault() {
        var context = new AnnotationConfigApplicationContext();
        try {
            context.setEnvironment(new MockEnvironment()
                    .withProperty("seatmap.feedback-context-key",
                            java.util.Base64.getEncoder().encodeToString(new byte[32])));
            var dataSource = new DriverManagerDataSource("jdbc:h2:mem:kafka_wiring_" + UUID.randomUUID().toString()
                    .replace("-", "") + ";DB_CLOSE_DELAY=-1", "sa", "");
            var beans = context.getBeanFactory();
            beans.registerSingleton("clock", Clock.fixed(Instant.parse("2026-12-16T02:10:00Z"), ZoneOffset.UTC));
            beans.registerSingleton("dataSource", dataSource);
            beans.registerSingleton("redis", new StringRedisTemplate());
            beans.registerSingleton("resource", new ResourceEligibilityClient(URI.create("http://127.0.0.1:1"),
                    Duration.ofMillis(50), () -> "service-token"));
            beans.registerSingleton("identities", (DetailController.IdentityResolver) (principal, roomId) -> null);
            beans.registerSingleton("kafkaTemplate", mock(KafkaTemplate.class));
            context.register(SeatMapConfiguration.class);
            context.refresh();

            DefaultErrorHandler handler = context.getBean(DefaultErrorHandler.class);
            assertThat(handler).isSameAs(context.getBean("seatMapKafkaErrorHandler"));
        } finally {
            context.close();
        }
        assertThat(context.isActive()).isFalse();
    }
}
