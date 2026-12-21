package cn.edu.cumt.campus.resource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 基于 Flyway 迁移与 Testcontainers MySQL 8.0 的真实数据库约束验证：
 * 证明迁移可在 MySQL 8.0 执行，且 CHECK/UNIQUE 约束与 UseCase 层校验语义一致（H2 create-drop 不执行这些约束）。
 * 本机无 Docker 守护进程时按 Testcontainers 约定自动跳过；GitHub Actions ubuntu runner 具备 Docker 时会实际执行。
 */
@Testcontainers(disabledWithoutDocker = true)
class MySqlMigrationSchemaTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.36")
            .withDatabaseName("campus_resource")
            .withUsername("resource_test")
            .withPassword("resource_test")
            .withUrlParam("useUnicode", "true")
            .withUrlParam("characterEncoding", "UTF-8");

    @Test
    void shouldApplyFlywayMigrationsAndEnforceCheckAndUniqueConstraintsOnMySql8() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("filesystem:../../database/resource/migration")
                .load();
        assertThat(flyway.migrate().migrationsExecuted).isGreaterThanOrEqualTo(2);

        try (Connection conn = DriverManager.getConnection(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())) {
            Set<String> checks = queryNames(conn,
                    "SELECT constraint_name FROM information_schema.table_constraints "
                            + "WHERE table_schema = DATABASE() AND constraint_type = 'CHECK'");
            assertThat(checks).contains(
                    "chk_building_type", "chk_task_trigger_mode", "chk_task_source_type",
                    "chk_task_stage", "chk_task_weekday", "chk_audit_category",
                    "chk_scope_source_status", "chk_rse_source_type");

            Set<String> uniques = queryNames(conn,
                    "SELECT constraint_name FROM information_schema.table_constraints "
                            + "WHERE table_schema = DATABASE() AND constraint_type = 'UNIQUE'");
            assertThat(uniques).contains(
                    "uk_building_id", "uk_academic_building_code", "uk_room_id",
                    "uk_building_room_no", "uk_scope_academic_venue", "uk_notice_version",
                    "uk_task_id", "uk_upload_idempotency_key");

            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO building (building_id, building_name, building_type, "
                        + "academic_building_code, campus) VALUES ('B2', '博学楼2号楼', 'TEACHING', '博2', '南湖校区')");
            }

            // CHECK 约束：非法 triggerMode/sourceType/stage 在真实 MySQL 中必须被拒绝
            assertThatThrownBy(() -> insertTask(conn, "TASK-MYSQL-BAD-TRIGGER", "BAD_MODE",
                    "ACADEMIC_EXCEL", "REGISTERED")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertTask(conn, "TASK-MYSQL-BAD-SOURCE", "SCHEDULED",
                    "BAD_SOURCE", "REGISTERED")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertTask(conn, "TASK-MYSQL-BAD-STAGE", "SCHEDULED",
                    "ACADEMIC_EXCEL", "BOGUS_STAGE")).isInstanceOf(SQLException.class);

            // UNIQUE 约束：同校区 academicBuildingCode 重复与 upload_idempotency_key 重复必须被拒绝
            assertThatThrownBy(() -> {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("INSERT INTO building (building_id, building_name, building_type, "
                            + "academic_building_code, campus) VALUES ('B7', '博学楼7号楼', 'TEACHING', '博2', '南湖校区')");
                }
            }).isInstanceOf(SQLException.class);

            insertTask(conn, "TASK-MYSQL-OK-1", "SCHEDULED", "ACADEMIC_EXCEL", "REGISTERED");
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE collection_task SET upload_idempotency_key = 'IDEM-DUP-0001' "
                        + "WHERE task_id = 'TASK-MYSQL-OK-1'");
            }
            assertThatThrownBy(() -> {
                insertTask(conn, "TASK-MYSQL-OK-2", "SCHEDULED", "ACADEMIC_EXCEL", "REGISTERED");
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("UPDATE collection_task SET upload_idempotency_key = 'IDEM-DUP-0001' "
                            + "WHERE task_id = 'TASK-MYSQL-OK-2'");
                }
            }).isInstanceOf(SQLException.class);
        }
    }

    private static Set<String> queryNames(Connection conn, String sql) throws SQLException {
        Set<String> names = new HashSet<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    private static void insertTask(Connection conn, String taskId, String triggerMode,
                                   String sourceType, String stage) throws SQLException {
        String sql = "INSERT INTO collection_task (task_id, round_id, trigger_mode, source_type, target_date, "
                + "term_code, academic_week, weekday, campus, building_id, venue_category, period_pair, stage) "
                + "VALUES (?, '20261219-0800', ?, ?, '2026-12-19', '2026-2027-1', 15, 6, '南湖校区', 'B2', "
                + "'公用多媒体', '3-4', ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, taskId);
            ps.setString(2, triggerMode);
            ps.setString(3, sourceType);
            ps.setString(4, stage);
            ps.executeUpdate();
        }
    }
}
