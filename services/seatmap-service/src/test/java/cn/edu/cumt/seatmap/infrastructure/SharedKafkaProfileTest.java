package cn.edu.cumt.seatmap.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SharedKafkaProfileTest {
    @Test
    void sharedProfileRequiresOptInAndSecuresBothDirectionsWithoutConnecting() throws IOException {
        var env = new StandardEnvironment();
        var sources = env.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        var loader = new YamlPropertySourceLoader();
        sources.addLast(loader.load("shared", new ClassPathResource("application-shared-kafka.yml")).getFirst());
        sources.addLast(loader.load("standard", new ClassPathResource("application.yml")).getFirst());
        sources.addFirst(new MapPropertySource("testOnly", Map.of("KAFKA_BOOTSTRAP_SERVERS", "localhost:9094",
                "KAFKA_SASL_JAAS_CONFIG", "unit-only", "KAFKA_SSL_TRUSTSTORE_LOCATION", "/test/ca.crt")));
        var props = Binder.get(env).bind("spring.kafka", KafkaProperties.class).get();
        assertThat(props.getListener().isAutoStartup()).isFalse();
        assertThat(props.getConsumer().getEnableAutoCommit()).isFalse();
        assertThat(props.getConsumer().getProperties()).containsEntry("allow.auto.create.topics", "false");
        for (var actual : java.util.List.of(props.buildConsumerProperties(null), props.buildProducerProperties(null))) {
            assertThat(actual).containsEntry("security.protocol", "SASL_SSL")
                    .containsEntry("sasl.mechanism", "SCRAM-SHA-256")
                    .containsEntry("sasl.jaas.config", "unit-only")
                    .containsEntry("ssl.endpoint.identification.algorithm", "HTTPS")
                    .containsEntry("ssl.truststore.type", "PEM")
                    .containsEntry("ssl.truststore.location", "/test/ca.crt");
        }
        sources.addFirst(new MapPropertySource("enable", Map.of("SEATMAP_KAFKA_LISTENER_AUTO_STARTUP", "true")));
        assertThat(Binder.get(env).bind("spring.kafka", KafkaProperties.class).get().getListener().isAutoStartup()).isTrue();
    }
}
