package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface NoticeDetailRepository extends JpaRepository<NoticeDetailEntity, Long> {
    List<NoticeDetailEntity> findByNoticeIdOrderByRowNoAsc(String noticeId);
    Optional<NoticeDetailEntity> findByNoticeIdAndRowId(String noticeId, String rowId);
}
