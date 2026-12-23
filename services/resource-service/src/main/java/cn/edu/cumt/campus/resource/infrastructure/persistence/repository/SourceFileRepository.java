package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SourceFileEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 归档原件元数据表（{@code source_file}）数据访问接口。
 */
public interface SourceFileRepository extends JpaRepository<SourceFileEntity, Long> {
    List<SourceFileEntity> findByNoticeId(String noticeId);
    List<SourceFileEntity> findByTaskId(String taskId);
}
