package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 教室双节段资格物化表（{@code room_slot_eligibility}）数据访问接口。
 */
public interface RoomSlotEligibilityRepository extends JpaRepository<RoomSlotEligibilityEntity, Long> {
    Optional<RoomSlotEligibilityEntity> findByRoomIdAndTargetDateAndPeriodPair(
            String roomId, LocalDate targetDate, String periodPair);

    List<RoomSlotEligibilityEntity> findByRoomIdInAndTargetDateAndPeriodPair(
            List<String> roomIds, LocalDate targetDate, String periodPair);

    List<RoomSlotEligibilityEntity> findByTargetDateAndPeriodPair(LocalDate targetDate, String periodPair);
}
