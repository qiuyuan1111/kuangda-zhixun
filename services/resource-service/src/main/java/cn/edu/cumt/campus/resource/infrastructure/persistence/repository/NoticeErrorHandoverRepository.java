package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeErrorHandoverEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface NoticeErrorHandoverRepository extends JpaRepository<NoticeErrorHandoverEntity, Long> {
    Optional<NoticeErrorHandoverEntity> findByTicketNo(String ticketNo);
}
