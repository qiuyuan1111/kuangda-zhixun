package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.agent.AgentToolDescriptor;
import cn.edu.cumt.campus.search.domain.port.GovernanceQueryPort;
import cn.edu.cumt.campus.search.domain.port.MonitorQueryPort;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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

    @Test
    void registersUnifiedReadOnlyDescriptorsAndInvokesBusinessTools() {
        CandidateQueryService candidates = mock(CandidateQueryService.class);
        NearbySearchService nearby = mock(NearbySearchService.class);
        ResourceQueryPort resource = mock(ResourceQueryPort.class);
        MonitorQueryPort monitor = mock(MonitorQueryPort.class);
        GovernanceQueryPort governance = mock(GovernanceQueryPort.class);
        AgentReadOnlyToolRegistry registry = new AgentReadOnlyToolRegistry(
                candidates, nearby, resource, monitor, governance);

        Set<String> names = registry.descriptors().stream().map(AgentToolDescriptor::name).collect(
                java.util.stream.Collectors.toSet());
        assertEquals(Set.of("room_search", "nearby_tide", "building_dir", "opening_rule",
                "room_eligible", "room_status", "restriction"), names);
        assertTrue(registry.descriptors().stream().allMatch(AgentToolDescriptor::readOnly));
        assertFalse(registry.describe("tide_peek").isPresent());

        LocalDate date = LocalDate.of(2026, 12, 28);
        List<BuildingBrief> buildings = List.of(new BuildingBrief("J1", "教1楼", "TEACHING"));
        EligibilitySnapshot snapshot = new EligibilitySnapshot(List.of(
                new RoomEligibility("J1-305", "J1", "教1楼", 3, "305", "公用多媒体",
                        RoomEligibility.AVAILABLE, null, false, null, null, null, null)),
                List.of(), "SNAP-1");
        MonitorFrame frame = new MonitorFrame("J1-305", 1, Instant.now(),
                List.of(new SeatState("POS-01", SeatState.AVAILABLE, true)));
        RestrictionSnapshot restriction = new RestrictionSnapshot("J1-305", 1, 1, List.of());
        when(resource.listBuildings("trace")).thenReturn(buildings);
        when(resource.getOpeningSlotMapping("trace")).thenReturn(null);
        when(resource.listRoomEligibility(date, "S3", "J1", "trace")).thenReturn(snapshot);
        when(monitor.getLatestState("J1-305", "trace")).thenReturn(Optional.of(frame));
        when(governance.getRestrictionSnapshot("J1-305", 1, "trace")).thenReturn(restriction);

        assertSame(buildings, registry.invoke("building_dir", null, "trace"));
        OpeningSlotMapping mapping = (OpeningSlotMapping) registry.invoke("opening_rule", null, "trace");
        assertEquals("3-4", mapping.periodPairFor("S3"), "A 规则未返回映射时使用冻结默认口径");
        assertSame(snapshot, registry.invoke("room_eligible",
                new AgentReadOnlyToolRegistry.RoomEligibilityQuery(date, "S3", "J1"), "trace"));
        AgentReadOnlyToolRegistry.RoomStatusData status = (AgentReadOnlyToolRegistry.RoomStatusData)
                registry.invoke("room_status", new AgentReadOnlyToolRegistry.RoomStatusQuery("J1-305"), "trace");
        assertTrue(status.frame().isPresent());
        assertSame(restriction, status.restrictions());
        assertFalse(status.restrictionsUnavailable());
        assertSame(restriction, registry.invoke("restriction",
                new AgentReadOnlyToolRegistry.RestrictionQuery("J1-305", 1), "trace"));

        BizException wrongType = assertThrows(BizException.class,
                () -> registry.invoke("room_eligible", new Object(), "trace"));
        assertEquals(ErrorCode.FORBIDDEN, wrongType.getErrorCode());
        assertEquals("只读工具参数类型不合法", wrongType.getMessage());
    }

    @Test
    void roomStatusMarksRestrictionUnavailableInsteadOfGuessingSeats() {
        CandidateQueryService candidates = mock(CandidateQueryService.class);
        NearbySearchService nearby = mock(NearbySearchService.class);
        ResourceQueryPort resource = mock(ResourceQueryPort.class);
        MonitorQueryPort monitor = mock(MonitorQueryPort.class);
        GovernanceQueryPort governance = mock(GovernanceQueryPort.class);
        AgentReadOnlyToolRegistry registry = new AgentReadOnlyToolRegistry(
                candidates, nearby, resource, monitor, governance);
        when(monitor.getLatestState("J1-305", "trace")).thenReturn(Optional.of(
                new MonitorFrame("J1-305", 1, Instant.now(),
                        List.of(new SeatState("POS-01", SeatState.AVAILABLE, true)))));
        when(governance.getRestrictionSnapshot("J1-305", 1, "trace"))
                .thenThrow(new UpstreamUnavailableException("governance down"));

        AgentReadOnlyToolRegistry.RoomStatusData status = registry.roomStatus(
                new AgentReadOnlyToolRegistry.RoomStatusQuery("J1-305"), "trace");

        assertTrue(status.restrictionsUnavailable());
        assertEquals(null, status.restrictions());
    }
}