package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ResourceAuditLogRepository extends JpaRepository<ResourceAuditLogEntity, Long> {
}
