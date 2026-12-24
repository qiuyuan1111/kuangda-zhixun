package cn.edu.cumt.campus.resource.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import cn.edu.cumt.campus.resource.infrastructure.persistence.type.UnsignedSmallIntJdbcType;
import cn.edu.cumt.campus.resource.infrastructure.persistence.type.UnsignedTinyIntJdbcType;
import org.hibernate.annotations.JdbcType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;

/**
 * 开放规则版本持久化实体（表 {@code opening_rule}），只增留痕维护时段映射与优先级策略。
 */
@Entity
@Table(name = "opening_rule")
public class OpeningRuleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_version", nullable = false, unique = true, length = 24)
    private String ruleVersion;

    @Column(name = "version_seq", nullable = false, unique = true)
    private Integer versionSeq;

    @Column(name = "base_version", length = 24)
    private String baseVersion;

    @Column(name = "is_current", nullable = false)
    private boolean current = false;

    @JdbcType(UnsignedSmallIntJdbcType.class)
    @Column(name = "review_timeout_minutes", nullable = false)
    private int reviewTimeoutMinutes = 60;

    @JdbcType(UnsignedTinyIntJdbcType.class)
    @Column(name = "prefetch_hour_local", nullable = false)
    private int prefetchHourLocal = 21;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "slot_mapping_json", nullable = false)
    private String slotMappingJson;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "validity_policy_json", nullable = false)
    private String validityPolicyJson;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "disable_policy_json", nullable = false)
    private String disablePolicyJson;

    @Column(name = "change_reason", nullable = false, length = 512)
    private String changeReason;

    @Column(name = "effective_at", nullable = false)
    private Instant effectiveAt = Instant.now();

    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public Long getId() { return id; }
    public String getRuleVersion() { return ruleVersion; }
    public void setRuleVersion(String ruleVersion) { this.ruleVersion = ruleVersion; }
    public Integer getVersionSeq() { return versionSeq; }
    public void setVersionSeq(Integer versionSeq) { this.versionSeq = versionSeq; }
    public String getBaseVersion() { return baseVersion; }
    public void setBaseVersion(String baseVersion) { this.baseVersion = baseVersion; }
    public boolean isCurrent() { return current; }
    public void setCurrent(boolean current) { this.current = current; }
    public int getReviewTimeoutMinutes() { return reviewTimeoutMinutes; }
    public void setReviewTimeoutMinutes(int reviewTimeoutMinutes) { this.reviewTimeoutMinutes = reviewTimeoutMinutes; }
    public int getPrefetchHourLocal() { return prefetchHourLocal; }
    public void setPrefetchHourLocal(int prefetchHourLocal) { this.prefetchHourLocal = prefetchHourLocal; }
    public String getSlotMappingJson() { return slotMappingJson; }
    public void setSlotMappingJson(String slotMappingJson) { this.slotMappingJson = slotMappingJson; }
    public String getValidityPolicyJson() { return validityPolicyJson; }
    public void setValidityPolicyJson(String validityPolicyJson) { this.validityPolicyJson = validityPolicyJson; }
    public String getDisablePolicyJson() { return disablePolicyJson; }
    public void setDisablePolicyJson(String disablePolicyJson) { this.disablePolicyJson = disablePolicyJson; }
    public String getChangeReason() { return changeReason; }
    public void setChangeReason(String changeReason) { this.changeReason = changeReason; }
    public Instant getEffectiveAt() { return effectiveAt; }
    public void setEffectiveAt(Instant effectiveAt) { this.effectiveAt = effectiveAt; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
