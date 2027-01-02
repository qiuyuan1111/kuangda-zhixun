package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EligibilityEventConsumerTest {
    private static final String TOPIC = "campus.room.eligibility.changed.v1";
    private static final LocalDate DAY = LocalDate.parse("2026-12-16");
    private static final RoomSlot ROOM = new RoomSlot("R001", DAY, "S3");
    private final ResourceCatalog catalog = new ResourceCatalog(new ResourceEligibilityClient(
            URI.create("http://127.0.0.1:1"), Duration.ofSeconds(1), () -> ""), Duration.ofSeconds(2));
    private final EligibilityEventConsumer consumer = new EligibilityEventConsumer(new EventJsonParser(), catalog);

    private ObjectNode sample() throws IOException {
        String message = Files.readString(Path.of("../../contracts/asyncapi/examples/room_eligibility_changed.json"));
        return (ObjectNode) new JsonMapper().readTree(message);
    }

    private void send(ObjectNode envelope) {
        consumer.onEligibilityChanged(new ConsumerRecord<>(TOPIC, 0, 1L,
                envelope.path("aggregateKey").asText(), envelope.toString()));
    }

    @Test
    void roomIsScopedAndDuplicateDoesNotRefreshAgain() throws IOException {
        var other = new RoomSlot("R002", DAY, "S3");
        long current = catalog.eligibilityRevision(ROOM);
        long second = catalog.eligibilityRevision(other);
        send(sample());
        long refreshed = catalog.eligibilityRevision(ROOM);
        assertThat(refreshed).isNotEqualTo(current);
        assertThat(catalog.eligibilityRevision(other)).isEqualTo(second);
        send(sample());
        assertThat(catalog.eligibilityRevision(ROOM)).isEqualTo(refreshed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOTICE", "SOURCE", "BUILDING", "RULE"})
    void validatesScopeBeforeInvalidation(String type) throws IOException {
        var message = sample();
        var data = (ObjectNode) message.get("payload");
        data.remove("roomId");
        data.put("scopeType", type);
        data.put("scopeKey", type + ":example");
        message.put("aggregateKey", type + ":example");
        var tomorrow = new RoomSlot("R001", DAY.plusDays(1), "S3");
        long current = catalog.eligibilityRevision(ROOM);
        long future = catalog.eligibilityRevision(tomorrow);
        assertThatThrownBy(() -> send(message)).isInstanceOf(InvalidProjectionEventException.class);
        assertThat(catalog.eligibilityRevision(ROOM)).isEqualTo(current);
        switch (type) {
            case "RULE" -> data.put("ruleVersion", "rule-1");
            case "BUILDING" -> data.put("buildingId", "B2");
            default -> data.put("date", DAY.toString()).put("slot", "3-4").put("scope", "B2");
        }
        send(message);
        assertThat(catalog.eligibilityRevision(ROOM)).isNotEqualTo(current);
        if ("NOTICE".equals(type) || "SOURCE".equals(type)) {
            assertThat(catalog.eligibilityRevision(tomorrow)).isEqualTo(future);
        }
    }

    @Test
    void rejectWrongTopicPayloadVersionPartitionAndInvalidDates() throws IOException {
        var message = sample();
        long revision = catalog.eligibilityRevision(ROOM);
        assertThatThrownBy(() -> consumer.onEligibilityChanged(new ConsumerRecord<>(TOPIC, 0, 1L, "wrong",
                message.toString()))).isInstanceOf(InvalidProjectionEventException.class);
        for (var bad : java.util.List.of(sample().put("sourceModule", "B"), sample().put("aggregateVersion", 17),
                sample().put("eventType", "layout.changed"), sample().put("extra", true))) {
            assertThatThrownBy(() -> send(bad)).isInstanceOf(InvalidProjectionEventException.class);
        }
        ((ObjectNode) message.get("payload")).put("date", "2026-02-31");
        assertThatThrownBy(() -> send(message)).isInstanceOf(InvalidProjectionEventException.class);
        assertThat(catalog.eligibilityRevision(ROOM)).isEqualTo(revision);
    }
}
