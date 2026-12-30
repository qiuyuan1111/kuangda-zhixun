package cn.edu.cumt.campus.search.infrastructure.tide;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.port.TideHistoryRepository;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TideSamplePortsTest {

    @Test
    void simulatedPortReturnsTenDeterministicDaysAndMarksSimulated() {
        SearchProperties properties = new SearchProperties();
        properties.getTide().getHistory().setMode("simulated");
        SimulatedTideSamplePort port = new SimulatedTideSamplePort(properties);
        LocalDate arrival = LocalDate.of(2026, 12, 27);

        List<RoomTideSample> first = port.listRoomHistory("B2-B204", arrival, "S3", "trace-1");
        List<RoomTideSample> second = port.listRoomHistory("B2-B204", arrival, "S3", "trace-2");

        assertEquals(10, first.size());
        assertEquals(second, first, "模拟样本必须确定性生成");
        assertEquals(LocalDate.of(2026, 12, 26), first.get(0).date());
        assertEquals(LocalDate.of(2026, 12, 17), first.get(9).date());
        assertTrue(first.stream().allMatch(RoomTideSample::roomAvailable));
        assertTrue(first.stream().allMatch(s -> s.decidableSeats() == 60 && s.unknownSeats() == 0));
        assertTrue(port.simulated());
    }

    @Test
    void jdbcPortDelegatesLookbackAndIsNotSimulated() {
        TideHistoryRepository repository = mock(TideHistoryRepository.class);
        SearchProperties properties = new SearchProperties();
        properties.getTide().getHistory().setLookbackDays(45);
        LocalDate arrival = LocalDate.of(2026, 12, 27);
        when(repository.listRoomHistory("R1", arrival, "S3", 45)).thenReturn(List.of());
        JdbcTideSamplePort port = new JdbcTideSamplePort(repository, properties);

        assertTrue(port.listRoomHistory("R1", arrival, "S3", "trace").isEmpty());
        verify(repository).listRoomHistory("R1", arrival, "S3", 45);
        assertFalse(port.simulated());
    }
}