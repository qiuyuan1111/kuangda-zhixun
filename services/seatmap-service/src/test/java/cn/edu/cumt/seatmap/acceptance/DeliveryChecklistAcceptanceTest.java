package cn.edu.cumt.seatmap.acceptance;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** D-NFR-11-T2 验收：核对源码分层、运行配置默认值与冻结接口文档清单一致性。 */
class DeliveryChecklistAcceptanceTest {
    private static final Path MODULE = Path.of(".");
    private static final Path REPO = Path.of("..", "..");
    private static final Path SOURCE_ROOT = MODULE.resolve("src/main/java/cn/edu/cumt/seatmap");

    @Test
    void tcD011T2SourceConfigAndInterfaceDocsMatchTheDeliveryChecklist() throws IOException {
        String readme = Files.readString(MODULE.resolve("README.md"), StandardCharsets.UTF_8);

        Set<String> inventory = sourceInventory();
        assertThat(inventory).contains(
                "SeatMapConfiguration.java",
                "SeatMapServiceApplication.java",
                "SeatMapRuntimeConfiguration.java",
                "SeatMapAuthProperties.java",
                "api/DetailController.java",
                "api/DetailErrorAdvice.java",
                "application/DetailPage.java",
                "application/DetailSnapshotReader.java",
                "application/ProjectionSyncService.java",
                "application/SeatMapQuery.java",
                "domain/ProjectionEvent.java",
                "domain/RoomEligibility.java",
                "domain/SeatObservation.java",
                "infrastructure/EventJsonParser.java",
                "infrastructure/JdbcAccessAudit.java",
                "infrastructure/JdbcLayoutProjection.java",
                "infrastructure/JdbcProjectionEventStore.java",
                "infrastructure/MonitorStateClient.java",
                "infrastructure/RedisPageMappings.java",
                "infrastructure/ResourceCatalog.java",
                "infrastructure/ResourceEligibilityClient.java",
                "infrastructure/SeatMapEventConsumer.java",
                "infrastructure/SeatMapKafkaConfiguration.java");
        assertThat(inventory).allSatisfy(entry -> assertThat(entry).matches(
                "(SeatMapConfiguration|SeatMapServiceApplication|SeatMapRuntimeConfiguration|SeatMapAuthProperties)\\.java|(api|application|domain|infrastructure)/[^/]+\\.java"));
        assertThat(inventory.stream().filter(name -> name.startsWith("api/")).count()).isGreaterThanOrEqualTo(2);
        assertThat(inventory.stream().filter(name -> name.startsWith("application/")).count()).isGreaterThanOrEqualTo(4);
        assertThat(inventory.stream().filter(name -> name.startsWith("domain/")).count()).isGreaterThanOrEqualTo(8);
        assertThat(inventory.stream().filter(name -> name.startsWith("infrastructure/")).count()).isGreaterThanOrEqualTo(10);

        String configuration = Files.readString(SOURCE_ROOT.resolve("SeatMapConfiguration.java"),
                StandardCharsets.UTF_8);
        String kafkaConfiguration = Files.readString(SOURCE_ROOT.resolve("infrastructure/SeatMapKafkaConfiguration.java"),
                StandardCharsets.UTF_8);
        for (String expected : List.of(
                "\"${seatmap.page-ttl:PT10M}\"",
                "\"${seatmap.layout-recheck:PT2S}\"",
                "\"${seatmap.service-version:dev}\"")) {
            assertThat(configuration).contains(expected);
        }
        for (String expected : List.of(
                "RETRY_INTERVAL_MILLIS = 500L",
                "MAX_RETRIES = 2L",
                "\"${seatmap.kafka.dlt-module:d}\"",
                "\"seatmap.kafka.error-handler-enabled\"",
                "\"[a-z0-9-]{1,16}\"")) {
            assertThat(kafkaConfiguration).contains(expected);
        }
        for (String expected : List.of(
                "- 端口：8084",
                "`contracts/openapi/module-d.yaml`",
                "`database/seatmap/migration/`",
                "`contracts/common/`、`contracts/asyncapi/`",
                "SSE 使用 Fetch+Bearer",
                "`seatmap.layout-recheck` 默认 `PT2S`",
                "`seatmap.page-ttl` 默认 `PT10M`",
                "`DefaultErrorHandler`（500ms 间隔、最多 2 次重试）",
                "`seatmap.kafka.dlt-module` 默认 `d`",
                "`seatmap.service-version` 默认 `dev`",
                "`seatmap.kafka.error-handler-enabled` 默认 `true`",
                "campus.seat.state.published.v1",
                "campus.monitor.invalid.v1",
                "campus.layout.changed.v1")) {
            assertThat(readme).contains(expected);
        }

        String pom = Files.readString(MODULE.resolve("pom.xml"), StandardCharsets.UTF_8);
        assertThat(pom).contains("<artifactId>seatmap-service</artifactId>", "<java.version>21</java.version>",
                "<arg>-Xlint:all</arg>", "<arg>-Werror</arg>");

        String openapi = Files.readString(REPO.resolve("contracts/openapi/module-d.yaml"), StandardCharsets.UTF_8);
        assertThat(openapi.lines().filter(line -> line.trim().startsWith("operationId:")).count()).isEqualTo(7);
        for (String expected : List.of(
                "  /api/v1/seatmap/rooms/{roomId}:",
                "  /api/v1/seatmap/rooms/{roomId}/stream:",
                "  /api/v1/seatmap/rooms/{roomId}/replay:",
                "  /api/v1/seatmap/rooms/{roomId}/feedback-contexts:",
                "  /api/v1/seatmap/agent-tools/rooms/{roomId}/availability:",
                "  /api/v1/seatmap/agent-tools/rooms/{roomId}/seat-map:",
                "  /api/v1/seatmap/agent-tools/rooms/{roomId}/context:",
                "operationId: IF_D_01",
                "operationId: IF_D_02",
                "operationId: IF_D_03",
                "operationId: D_API_05",
                "operationId: D_API_06",
                "operationId: D_API_07",
                "operationId: D_API_08",
                "x-interface-id: IF-D-01",
                "x-interface-id: IF-D-02",
                "x-interface-id: IF-D-03",
                "x-interface-id: D-API-05",
                "x-interface-id: D-API-06",
                "x-interface-id: D-API-07",
                "x-interface-id: D-API-08",
                "DetailResponse:",
                "Detail:",
                "Seat:",
                "DisplayState:",
                "ReplayResponse:",
                "layoutVersion:",
                "noticeSlot:",
                "latestCaptureTime:",
                "highlightFlag:",
                "seatKey:",
                "displayState:",
                "FREE",
                "OCCUPIED",
                "UNCONFIRMED",
                "RESERVED_BY_ITEM")) {
            assertThat(openapi).contains(expected);
        }
        Path common = REPO.resolve("contracts/common");
        for (String file : List.of("call_policies.csv", "errors.csv", "log_fields.csv",
                "response.schema.json", "response_examples.json")) {
            assertThat(common.resolve(file)).isRegularFile();
        }

        String topics = Files.readString(REPO.resolve("contracts/asyncapi/topics.csv"), StandardCharsets.UTF_8);
        assertThat(lineFor(topics, "campus.seat.state.published.v1"))
                .contains("campus-d-seat_state_published-v1", "campus.seat.state.published.v1.dlt.<module>");
        assertThat(lineFor(topics, "campus.monitor.invalid.v1"))
                .contains("campus-d-monitor_invalid-v1", "campus.monitor.invalid.v1.dlt.<module>");
        assertThat(lineFor(topics, "campus.layout.changed.v1"))
                .contains("campus-d-layout_changed-v1", "campus.layout.changed.v1.dlt.<module>");

        Path migrations = REPO.resolve("database/seatmap/migration");
        assertThat(migrations).isDirectory();
        for (String file : List.of("V20261215_001__init_seatmap.sql", "V20261215_002__display_and_audit.sql",
                "V20261217_003__add_feedback_context_issue.sql")) {
            assertThat(migrations.resolve(file)).isRegularFile();
        }
        assertThat(Files.readString(migrations.resolve("V20261215_001__init_seatmap.sql"), StandardCharsets.UTF_8))
                .contains("CREATE TABLE layout_projection", "CREATE TABLE layout_position",
                        "CREATE TABLE layout_head");
        assertThat(Files.readString(migrations.resolve("V20261215_002__display_and_audit.sql"), StandardCharsets.UTF_8))
                .contains("CREATE TABLE seat_display_state", "CREATE TABLE inbox_event",
                        "CREATE TABLE display_audit_log");
        assertThat(Files.readString(migrations.resolve("V20261217_003__add_feedback_context_issue.sql"),
                StandardCharsets.UTF_8)).contains("CREATE TABLE feedback_context_issue");
    }

    private static Set<String> sourceInventory() throws IOException {
        try (Stream<Path> paths = Files.walk(SOURCE_ROOT)) {
            return paths.filter(Files::isRegularFile)
                    .map(path -> SOURCE_ROOT.relativize(path).toString().replace('\\', '/'))
                    .collect(Collectors.toCollection(TreeSet::new));
        }
    }

    private static String lineFor(String content, String needle) {
        return content.lines().filter(line -> line.contains(needle)).findFirst()
                .orElseThrow(() -> new AssertionError("未找到接口约定行: " + needle));
    }
}
