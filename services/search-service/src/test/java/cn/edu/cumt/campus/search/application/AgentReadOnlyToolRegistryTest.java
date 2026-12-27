package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class AgentReadOnlyToolRegistryTest {

    @Test
    void rejectsUnknownAndUnregisteredToolsWithoutExecutingAnyService() {
        CandidateQueryService candidates = mock(CandidateQueryService.class);
        NearbySearchService nearby = mock(NearbySearchService.class);
        AgentReadOnlyToolRegistry registry = new AgentReadOnlyToolRegistry(candidates, nearby);

        BizException unknown = assertThrows(BizException.class,
                () -> registry.invoke("unknown_tool", new Object(), "trace"));
        BizException tidePeek = assertThrows(BizException.class,
                () -> registry.invoke("tide_peek", new Object(), "trace"));

        assertEquals(ErrorCode.FORBIDDEN, unknown.getErrorCode());
        assertEquals(ErrorCode.FORBIDDEN, tidePeek.getErrorCode());
        verifyNoInteractions(candidates, nearby);
    }
}
