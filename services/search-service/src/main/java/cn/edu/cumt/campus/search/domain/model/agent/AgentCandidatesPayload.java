package cn.edu.cumt.campus.search.domain.model.agent;

import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;

import java.time.OffsetDateTime;
import java.util.List;

public record AgentCandidatesPayload(
        List<RoomCandidate> items,
        String sortRule,
        List<UnavailableScope> unavailableScopes,
        OffsetDateTime generatedAt
) {
}
