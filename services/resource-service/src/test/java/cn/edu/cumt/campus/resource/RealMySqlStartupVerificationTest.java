package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 真实 MySQL 8 启动验证（需外部提供空库，CI/无 MySQL 环境按条件自动跳过）：
 * - 由 Flyway 执行 database/resource/migration 三份冻结迁移；
 * - Spring 上下文以默认生产配置 spring.jpa.hibernate.ddl-auto=validate 启动（不绕过校验）；
 * - 验证 TINYINT/SMALLINT UNSIGNED 等冻结列映射可被 Hibernate 校验通过，且无符号上限值可正确写入/读回；
 * - 验证 /actuator/health 可用。
 *
 * 运行方式（本机隔离 MySQL 示例）：
 *   RESOURCE_IT_MYSQL_URL=jdbc:mysql://127.0.0.1:3307/campus_resource_it?... \
 *   RESOURCE_IT_MYSQL_USER=root RESOURCE_IT_MYSQL_PASSWORD= \
 *   mvn -f services/resource-service/pom.xml -Dtest=RealMySqlStartupVerificationTest test
 */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "RESOURCE_IT_MYSQL_URL", matches = ".+")
class RealMySqlStartupVerificationTest {

    @DynamicPropertySource
    static void realMySqlProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("RESOURCE_IT_MYSQL_URL"));
        registry.add("spring.datasource.username",
                () -> System.getenv().getOrDefault("RESOURCE_IT_MYSQL_USER", "root"));
        registry.add("spring.datasource.password",
                () -> System.getenv().getOrDefault("RESOURCE_IT_MYSQL_PASSWORD", ""));
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations", () -> "filesystem:../../database/resource/migration");
        registry.add("campus.resource.collector.enabled", () -> "false");
        registry.add("campus.resource.outbox.kafka-enabled", () -> "false");
        registry.add("campus.resource.review.overdue-check-interval-ms", () -> "3600000");
        registry.add("campus.resource.review.overdue-initial-delay-ms", () -> "3600000");
        registry.add("campus.resource.storage.local-root", () -> "./target/test-data/obs-real-mysql-it");
        registry.add("campus.resource.auth.jwks-uri", () -> "");
    }

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private MockMvc mockMvc;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private AcademicCalendarRepository calendarRepository;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;

    @Test
    void shouldStartWithValidateOnRealMySql8AndBindUnsignedBoundaries() throws Exception {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1", Integer.class))
                .isGreaterThanOrEqualTo(3);
        // 冻结迁移列类型保持原样：tinyint unsigned / smallint unsigned，不通过改表绕过校验
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COLUMN_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'academic_calendar' AND COLUMN_NAME = 'academic_week'", String.class))
                .isEqualToIgnoringCase("tinyint unsigned");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COLUMN_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'seat_position' AND COLUMN_NAME = 'row_no'", String.class))
                .isEqualToIgnoringCase("smallint unsigned");

        // TINYINT UNSIGNED 上限（255）与 SMALLINT UNSIGNED 上限/超过有符号上限值（65535/32768）经 Hibernate 写入
        AcademicCalendarEntity calendar = new AcademicCalendarEntity();
        calendar.setCalendarDate(LocalDate.of(2026, 12, 22));
        calendar.setTermCode("2026-2027-1");
        calendar.setAcademicWeek(255);
        calendar.setWeekday(7);
        calendarRepository.saveAndFlush(calendar);

        BuildingEntity building = new BuildingEntity();
        building.setBuildingId("B-IT");
        building.setBuildingName("真实MySQL校验楼");
        building.setAcademicBuildingCode("博IT");
        building.setBuildingType("TEACHING");
        building.setCampus("南湖校区");
        building.setEnabled(true);
        buildingRepository.saveAndFlush(building);

        ClassroomEntity room = new ClassroomEntity();
        room.setRoomId("B-IT-R1");
        room.setBuildingId("B-IT");
        room.setFloorNo((short) 1);
        room.setRoomNo("R1");
        room.setAcademicVenueName("博IT-R1");
        room.setVenueCategory("公用多媒体");
        room.setEnabled(true);
        room.setTemporarilyClosed(false);
        classroomRepository.saveAndFlush(room);

        SeatLayoutEntity layout = new SeatLayoutEntity();
        layout.setRoomId("B-IT-R1");
        layout.setLayoutVersion(1);
        layout.setCapacity(1);
        layout.setGridRows(65535);
        layout.setGridCols(65535);
        layout.setStatus("DRAFT");
        seatLayoutRepository.saveAndFlush(layout);

        SeatPositionEntity position = new SeatPositionEntity();
        position.setRoomId("B-IT-R1");
        position.setLayoutVersion(1);
        position.setPosId("P-IT-1");
        position.setRowNo(32768);
        position.setColNo(65535);
        position.setCoordX(new BigDecimal("1.0000"));
        position.setCoordY(new BigDecimal("2.0000"));
        seatPositionRepository.saveAndFlush(position);

        EntityManager em = entityManagerFactory.createEntityManager();
        try {
            AcademicCalendarEntity reloadedCalendar = em.find(AcademicCalendarEntity.class, calendar.getId());
            assertThat(reloadedCalendar.getAcademicWeek()).isEqualTo(255);
            assertThat(reloadedCalendar.getWeekday()).isEqualTo(7);
            SeatLayoutEntity reloadedLayout = em.find(SeatLayoutEntity.class, layout.getId());
            assertThat(reloadedLayout.getGridRows()).isEqualTo(65535);
            assertThat(reloadedLayout.getGridCols()).isEqualTo(65535);
            SeatPositionEntity reloadedPosition = em.find(SeatPositionEntity.class, position.getId());
            assertThat(reloadedPosition.getRowNo()).isEqualTo(32768);
            assertThat(reloadedPosition.getColNo()).isEqualTo(65535);
        } finally {
            em.close();
        }

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
