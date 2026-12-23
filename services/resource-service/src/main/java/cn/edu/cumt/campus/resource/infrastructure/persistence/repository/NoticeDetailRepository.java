package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 公告明细表（{@code notice_detail}）数据访问接口。
 */
public interface NoticeDetailRepository extends JpaRepository<NoticeDetailEntity, Long> {
    List<NoticeDetailEntity> findByNoticeIdOrderByRowNoAsc(String noticeId);
    Optional<NoticeDetailEntity> findByNoticeIdAndRowId(String noticeId, String rowId);
}
