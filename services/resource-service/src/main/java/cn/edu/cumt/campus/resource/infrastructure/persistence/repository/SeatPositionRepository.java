package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 座位坐标明细表（{@code seat_position}）数据访问接口。
 */
public interface SeatPositionRepository extends JpaRepository<SeatPositionEntity, Long> {
    List<SeatPositionEntity> findByRoomIdAndLayoutVersionOrderByRowNoAscColNoAsc(String roomId, Integer layoutVersion);
}
