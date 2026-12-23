package cn.edu.cumt.campus.resource.infrastructure.persistence.repository;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 开放规则版本表（{@code opening_rule}）数据访问接口。
 */
public interface OpeningRuleRepository extends JpaRepository<OpeningRuleEntity, Long> {
    Optional<OpeningRuleEntity> findFirstByCurrentTrueOrderByVersionSeqDesc();
    Optional<OpeningRuleEntity> findByRuleVersion(String ruleVersion);
}
