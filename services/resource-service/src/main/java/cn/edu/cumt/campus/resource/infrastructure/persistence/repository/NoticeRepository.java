package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 公告主表（{@code notice}）数据访问接口。
 */
public interface NoticeRepository extends JpaRepository<NoticeEntity, Long> {
    Optional<NoticeEntity> findByNoticeId(String noticeId);

    Optional<NoticeEntity> findByNoticeVersion(String noticeVersion);

    Optional<NoticeEntity> findByNoticeVersionIgnoreCase(String noticeVersion);

    List<NoticeEntity> findByStatusAndOverdueNotifiedFalseAndReviewDueAtLessThanEqualOrderByReviewDueAtAsc(
            String status, Instant now);

    List<NoticeEntity> findByTargetDateAndPeriodPairIn(
            LocalDate targetDate, Collection<String> periodPairs);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE NoticeEntity n SET n.overdueNotified = true, n.updatedAt = :now "
            + "WHERE n.id = :id AND n.status = 'PENDING_REVIEW' AND n.overdueNotified = false")
    int markOverdueNotifiedIfPending(@Param("id") Long id, @Param("now") Instant now);
}
