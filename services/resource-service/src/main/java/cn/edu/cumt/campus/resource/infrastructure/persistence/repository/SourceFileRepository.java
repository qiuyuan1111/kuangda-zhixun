package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SourceFileEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SourceFileRepository extends JpaRepository<SourceFileEntity, Long> {
    List<SourceFileEntity> findByNoticeId(String noticeId);
    List<SourceFileEntity> findByTaskId(String taskId);
}
