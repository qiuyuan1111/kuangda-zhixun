package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SeatLayoutRepository extends JpaRepository<SeatLayoutEntity, Long> {
    Optional<SeatLayoutEntity> findByRoomIdAndLayoutVersion(String roomId, Integer layoutVersion);
    Optional<SeatLayoutEntity> findFirstByRoomIdAndStatusOrderByLayoutVersionDesc(String roomId, String status);
    List<SeatLayoutEntity> findByRoomIdOrderByLayoutVersionDesc(String roomId);
}
