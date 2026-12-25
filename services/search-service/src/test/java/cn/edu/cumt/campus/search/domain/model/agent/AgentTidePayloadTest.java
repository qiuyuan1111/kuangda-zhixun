package cn.edu.cumt.campus.search.domain.model.agent;

import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentTidePayloadTest {

    @Test
    void serializesExactlyNineNearbyDataFieldsWithoutMessageAndKeepsNullSeatValues() throws Exception {
        OffsetDateTime now = OffsetDateTime.parse("2026-12-25T08:00:00+08:00");
        NearbyResult result = new NearbyResult("rec-1",
                List.of(new NearbyBuilding("J1", "教1楼", 5, 2, "MATRIX")),
                List.of(new NearbyRoomItem("J1-305", "J1", 3, "305", "AVAILABLE",
                        null, null, null, "INSUFFICIENT", "REALTIME", "MEASURED", 0, "楼内排序")),
                List.of("NO_LIVE_STATE"), "tide-1.0", "floor-1.0", now, now.plusSeconds(60),
                List.of(), "不得进入事件");
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        JsonNode json = mapper.readTree(mapper.writeValueAsString(AgentTidePayload.from(result)));

        java.util.Set<String> fields = new java.util.HashSet<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertEquals(Set.of("recommendId", "targetBuildings", "items", "degradeReason", "tideRuleVersion",
                "floorCostVersion", "generatedAt", "expiresAt", "unavailableScopes"), fields);
        assertFalse(json.has("message"));
        assertTrue(json.get("items").get(0).has("freeSeatNow"));
        assertTrue(json.get("items").get(0).get("freeSeatNow").isNull());
        assertTrue(json.get("items").get(0).get("freeSeatLow").isNull());
        assertTrue(json.get("items").get(0).get("freeSeatHigh").isNull());
    }
}
