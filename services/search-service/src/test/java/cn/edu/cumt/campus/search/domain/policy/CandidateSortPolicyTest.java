package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CandidateSortPolicyTest {

    private static RoomCandidate c(String id, String building, int floor, String roomNo, Integer free) {
        return new RoomCandidate(id, building, floor, roomNo, "AVAILABLE", "S3-S4", free, null, StaleState.UNKNOWN, null);
    }

    @Test
    void freeDescPutsUnknownLastAndTiesByLocation() {
        List<RoomCandidate> list = new ArrayList<>(List.of(
                c("r-unknown", "J1", 1, "101", null),
                c("r3", "J2", 2, "201", 5),
                c("r2", "J1", 3, "302", 5),
                c("r1", "J1", 2, "201", 5),
                c("r4", "J3", 1, "101", 9)
        ));
        list.sort(CandidateSortPolicy.comparator(SortOption.FREE_DESC));
        assertEquals(List.of("r4", "r1", "r2", "r3", "r-unknown"),
                list.stream().map(RoomCandidate::roomId).toList());
    }

    @Test
    void locationAscIgnoresFreeCount() {
        List<RoomCandidate> list = new ArrayList<>(List.of(
                c("r3", "J2", 1, "101", 9),
                c("r2", "J1", 3, "302", 0),
                c("r1", "J1", 2, "101", null),
                c("r0", "J1", 2, "102", 3)
        ));
        list.sort(CandidateSortPolicy.comparator(SortOption.LOCATION_ASC));
        assertEquals(List.of("r1", "r0", "r2", "r3"),
                list.stream().map(RoomCandidate::roomId).toList());
    }
}
