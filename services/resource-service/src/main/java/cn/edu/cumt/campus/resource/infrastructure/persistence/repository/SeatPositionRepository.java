package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SeatPositionRepository extends JpaRepository<SeatPositionEntity, Long> {
    List<SeatPositionEntity> findByRoomIdAndLayoutVersionOrderByRowNoAscColNoAsc(String roomId, Integer layoutVersion);
}
