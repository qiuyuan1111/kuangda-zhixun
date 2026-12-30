package cn.edu.cumt.campus.search.infrastructure.kafka;

import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeatStatePublishedParserTest {

    private final SeatStatePublishedParser parser = new SeatStatePublishedParser(new ObjectMapper());

    @Test
    void parsesValidIfB01EventAndCountsSeats() {
        Optional<TideFrameSample> parsed = parser.parse("""
                {
                  "eventId": "550e8400-e29b-41d4-a716-000000000003",
                  "eventType": "seat.state.published",
                  "schemaVersion": 1,
                  "sourceModule": "B",
                  "aggregateKey": "B2-B204:CAM1",
                  "aggregateVersion": 7,
                  "occurredAt": "2026-12-26T10:00:02+08:00",
                  "traceId": "a42f92b0-9d71-4bd4-82e4-8d3417340321",
                  "payload": {
                    "roomId": "B2-B204",
                    "layoutVersion": 2,
                    "cameraId": "CAM1",
                    "sessionId": "11",
                    "captureTime": "2026-12-26T10:00:00+08:00",
                    "publishTime": "2026-12-26T10:00:01+08:00",
                    "source": "LIVE",
                    "modelVersion": "cpu-v1",
                    "seats": [
                      {"posId": "P1", "state": "AVAILABLE", "valid": true},
                      {"posId": "P2", "state": "OCCUPIED", "valid": true},
                      {"posId": "P3", "state": "RESERVED_BY_ITEM", "valid": true},
                      {"posId": "P4", "state": "UNKNOWN", "valid": true},
                      {"posId": "P5", "state": "UNKNOWN", "valid": false}
                    ]
                  }
                }
                """);

        assertTrue(parsed.isPresent());
        TideFrameSample sample = parsed.get();
        assertEquals("B2-B204", sample.roomId());
        assertEquals("CAM1", sample.cameraId());
        assertEquals(7, sample.aggregateVersion());
        assertEquals(Instant.parse("2026-12-26T02:00:00Z"), sample.captureTime());
        assertEquals(3, sample.decidableSeats());
        assertEquals(2, sample.unknownSeats());
        assertEquals(1, sample.recommendableFree());
    }

    @Test
    void rejectsInvalidContractFields() {
        assertTrue(parser.parse("not-json").isEmpty());
        assertTrue(parser.parse("{}").isEmpty());
        assertTrue(parser.parse(validJson().replace("\"schemaVersion\": 1", "\"schemaVersion\": 2")).isEmpty());
        assertTrue(parser.parse(validJson().replace("\"eventType\": \"seat.state.published\"",
                "\"eventType\": \"monitor.invalid\"")).isEmpty());
        assertTrue(parser.parse(validJson().replace("\"sourceModule\": \"B\"", "\"sourceModule\": \"D\"")).isEmpty());
        assertTrue(parser.parse(validJson().replace("\"aggregateKey\": \"R1:CAM1\",", "")).isEmpty());
        assertTrue(parser.parse(validJson().replace("\"aggregateKey\": \"R1:CAM1\"",
                "\"aggregateKey\": \"\"")).isEmpty());
        assertTrue(parser.parse(validJson().replace("\"aggregateKey\": \"R1:CAM1\"",
                "\"aggregateKey\": \"" + "x".repeat(257) + "\"")).isEmpty());
        assertTrue(parser.parse(validJson().replace("\"valid\": false, \"state\": \"UNKNOWN\"",
                "\"valid\": false, \"state\": \"AVAILABLE\"")).isEmpty());
    }

    private static String validJson() {
        return """
                {
                  "eventId": "550e8400-e29b-41d4-a716-000000000003",
                  "eventType": "seat.state.published",
                  "schemaVersion": 1,
                  "sourceModule": "B",
                  "aggregateKey": "R1:CAM1",
                  "aggregateVersion": 1,
                  "occurredAt": "2026-12-26T10:00:02+08:00",
                  "traceId": "a42f92b0-9d71-4bd4-82e4-8d3417340321",
                  "payload": {
                    "roomId": "R1",
                    "layoutVersion": 1,
                    "cameraId": "CAM1",
                    "sessionId": "1",
                    "captureTime": "2026-12-26T10:00:00+08:00",
                    "publishTime": "2026-12-26T10:00:01+08:00",
                    "source": "SIMULATED",
                    "modelVersion": "1",
                    "seats": [
                      {"posId": "P1", "state": "AVAILABLE", "valid": true},
                      {"posId": "P2", "valid": false, "state": "UNKNOWN"}
                    ]
                  }
                }
                """;
    }
}