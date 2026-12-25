package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 只追加审计日志表（{@code resource_audit_log}）数据访问接口。
 */
public interface ResourceAuditLogRepository extends JpaRepository<ResourceAuditLogEntity, Long> {
}
