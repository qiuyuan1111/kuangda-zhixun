package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface NoticeRepository extends JpaRepository<NoticeEntity, Long> {
    Optional<NoticeEntity> findByNoticeId(String noticeId);

    Optional<NoticeEntity> findByNoticeVersion(String noticeVersion);

    Optional<NoticeEntity> findByNoticeVersionIgnoreCase(String noticeVersion);
}
