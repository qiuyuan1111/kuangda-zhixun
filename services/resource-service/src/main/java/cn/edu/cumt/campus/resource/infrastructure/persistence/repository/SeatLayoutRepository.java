package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 座位布局版本主表（{@code seat_layout}）数据访问接口。
 */
public interface SeatLayoutRepository extends JpaRepository<SeatLayoutEntity, Long> {
    Optional<SeatLayoutEntity> findByRoomIdAndLayoutVersion(String roomId, Integer layoutVersion);
    Optional<SeatLayoutEntity> findFirstByRoomIdAndStatusOrderByLayoutVersionDesc(String roomId, String status);
    List<SeatLayoutEntity> findByRoomIdOrderByLayoutVersionDesc(String roomId);
}
