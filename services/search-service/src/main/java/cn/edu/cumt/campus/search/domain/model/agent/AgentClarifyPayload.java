package cn.edu.cumt.campus.search.domain.model.agent;

import java.util.List;

public record AgentClarifyPayload(int round, List<SlotName> missingSlots, String question) {
}
