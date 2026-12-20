package cn.edu.cumt.campus.resource;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 冻结 Flyway 迁移 SQL 与 UseCase 校验规则的静态对照（无需 Docker/MySQL，始终执行）：
 * 保证枚举、长度、唯一键和有效期策略默认值与迁移约束保持一致；真实 MySQL 约束执行由
 * MySqlMigrationSchemaTest 在具备 Docker 守护进程的环境补充验证。
 */
class MigrationConstraintAlignmentTest {

    private static final Path MIGRATION_DIR = Path.of("../../database/resource/migration");

    @Test
    void shouldAlignUseCaseValidationWithFrozenMigrationConstraints() throws Exception {
        String init = Files.readString(MIGRATION_DIR.resolve("V20261215_001__init_resource.sql"), StandardCharsets.UTF_8);
        String baseline = Files.readString(
                MIGRATION_DIR.resolve("V20261216_002__add_handover_and_baseline_config.sql"), StandardCharsets.UTF_8);

        // 楼栋/教室/布局字段长度与 UseCase 校验上限一致
        assertThat(init).contains(
                "`building_name` VARCHAR(64)",
                "`academic_building_code` VARCHAR(32)",
                "`academic_venue_name` VARCHAR(64)",
                "`venue_category` VARCHAR(32)",
                "`change_summary` VARCHAR(255)",
                "`pos_id` VARCHAR(64)",
                "`prev_pos_id` VARCHAR(64)",
                "`upload_idempotency_key` VARCHAR(64)",
                "`last_error_code` VARCHAR(32)",
                "`last_error_msg` VARCHAR(512)");

        // 唯一键与 UseCase 冲突校验一致
        assertThat(init).contains(
                "UNIQUE KEY `uk_building_id` (`building_id`)",
                "UNIQUE KEY `uk_academic_building_code` (`campus`, `academic_building_code`)",
                "UNIQUE KEY `uk_building_room_no` (`building_id`, `room_no`)",
                "UNIQUE KEY `uk_scope_academic_venue` (`building_id`, `venue_category`, `academic_venue_name`)",
                "UNIQUE KEY `uk_upload_idempotency_key` (`upload_idempotency_key`)");

        // A-API-17/18 枚举 CHECK 与 CollectionTaskUseCase 校验集合一致
        assertThat(init).contains(
                "CONSTRAINT `chk_task_trigger_mode` CHECK (`trigger_mode` IN ('SCHEDULED', 'MANUAL_TRIGGER', 'MANUAL_UPLOAD'))",
                "CONSTRAINT `chk_task_source_type` CHECK (`source_type` IN ('ACADEMIC_EXCEL', 'WECHAT_IMAGE'))",
                "CONSTRAINT `chk_task_stage` CHECK (`stage` IN ('REGISTERED', 'FETCHING', 'FETCH_RETRYING', "
                        + "'FETCH_FAILED', 'UPLOADING', 'UPLOAD_FAILED', 'UPLOADED', 'PARSED'))");

        // 基线规则默认有效期策略/时段映射与 NoticeValidityPolicy 默认值保持一致
        assertThat(baseline).contains(
                "'expireAtSlotEnd', TRUE",
                "'start', '08:00', 'end', '09:50'",
                "'start', '10:10', 'end', '12:00'",
                "'start', '14:00', 'end', '15:50'",
                "'start', '16:10', 'end', '18:00'",
                "'start', '19:00', 'end', '20:50'",
                "'priorityOrder', JSON_ARRAY('BUILDING_DISABLED', 'ROOM_DISABLED', 'TEMP_CLOSED', "
                        + "'SOURCE_UNAVAILABLE', 'NO_OR_EXPIRED_NOTICE', 'NOT_LISTED')");
    }
}
