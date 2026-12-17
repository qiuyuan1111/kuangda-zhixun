package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CandidateSortPolicyTest {

    private static RoomCandidate c(String id, String building, int floor, String roomNo, Integer free) {
        return new RoomCandidate(id, building, floor, roomNo, "AVAILABLE", "S3-S4", free, null, StaleState.UNKNOWN, null);
    }

    private static List<String> idsAfterSort(List<RoomCandidate> source, SortOption option) {
        List<RoomCandidate> list = new ArrayList<>(source);
        list.sort(CandidateSortPolicy.comparator(option));
        return list.stream().map(RoomCandidate::roomId).toList();
    }

    @Test
    void freeDescTiesUseBuildingThenRoomNoThenRoomIdButNotFloor() {
        List<RoomCandidate> source = List.of(
                c("r-id-2", "J1", 4, "305", 5),
                c("r-id-1", "J1", 1, "305", 5),
                c("r-floor-1", "J1", 1, "201", 5),
                c("r-building-j2", "J2", 1, "101", 5)
        );
        // 并列：building 升序 → roomNo 升序 → roomId 升序；FREE_DESC 的并列序不含 floor
        assertEquals(List.of("r-floor-1", "r-id-1", "r-id-2", "r-building-j2"),
                idsAfterSort(source, SortOption.FREE_DESC));
    }

    @Test
    void freeDescAllUnknownKeepsAllItemsOrderedByLocationKeys() {
        List<RoomCandidate> source = List.of(
                c("r3", "J2", 1, "101", null),
                c("r2", "J1", 2, "306", null),
                c("r1", "J1", 2, "305", null)
        );
        assertEquals(List.of("r1", "r2", "r3"), idsAfterSort(source, SortOption.FREE_DESC));
    }

    @Test
    void locationAscOrdersFloorNumericallyAndIgnoresFreeCount() {
        List<RoomCandidate> source = List.of(
                c("r-floor-10", "J1", 10, "1001", 5),
                c("r-floor-2", "J1", 2, "102", null),
                c("r-floor-2-a", "J1", 2, "101", 99),
                c("r-j2", "J2", 1, "101", 50)
        );
        assertEquals(List.of("r-floor-2-a", "r-floor-2", "r-floor-10", "r-j2"),
                idsAfterSort(source, SortOption.LOCATION_ASC));
    }

    @Test
    void sortingIsRepeatableForSameSnapshot() {
        List<RoomCandidate> source = List.of(
                c("r3", "J1", 3, "305", 5),
                c("r1", "J1", 1, "101", null),
                c("r2", "J2", 2, "201", 5),
                c("r4", "J1", 2, "102", 8)
        );
        List<String> first = idsAfterSort(source, SortOption.FREE_DESC);
        for (int i = 0; i < 3; i++) {
            List<RoomCandidate> shuffled = new ArrayList<>(source);
            Collections.shuffle(shuffled);
            assertEquals(first, idsAfterSort(shuffled, SortOption.FREE_DESC));
        }
        assertEquals(List.of("r4", "r3", "r2", "r1"), first);
    }

    @Test
    void ruleTextMatchesContractAndParseDefaultsToFreeDesc() {
        assertEquals("可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末", SortOption.FREE_DESC.ruleText());
        assertEquals("教学楼编码、楼层、房间号升序", SortOption.LOCATION_ASC.ruleText());
        assertEquals(SortOption.FREE_DESC, SortOption.parse(null));
        assertEquals(SortOption.FREE_DESC, SortOption.parse("  "));
        assertEquals(SortOption.LOCATION_ASC, SortOption.parse("LOCATION_ASC"));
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
