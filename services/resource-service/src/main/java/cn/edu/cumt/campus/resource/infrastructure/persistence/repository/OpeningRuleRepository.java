package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface OpeningRuleRepository extends JpaRepository<OpeningRuleEntity, Long> {
    Optional<OpeningRuleEntity> findFirstByCurrentTrueOrderByVersionSeqDesc();
    Optional<OpeningRuleEntity> findByRuleVersion(String ruleVersion);
}
