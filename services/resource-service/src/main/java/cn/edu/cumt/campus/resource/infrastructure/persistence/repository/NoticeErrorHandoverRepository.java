package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeErrorHandoverEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 公告错误移交表（{@code notice_error_handover}）数据访问接口。
 */
public interface NoticeErrorHandoverRepository extends JpaRepository<NoticeErrorHandoverEntity, Long> {
    Optional<NoticeErrorHandoverEntity> findByTicketNo(String ticketNo);
}
