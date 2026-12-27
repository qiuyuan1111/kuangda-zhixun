package cn.edu.cumt.seatmap.agent;

import cn.edu.cumt.seatmap.SeatMapAuthProperties;
import cn.edu.cumt.seatmap.application.AgentSeatTools;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import cn.edu.cumt.seatmap.infrastructure.SeatMapBearerAuthFilter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/** 仅在测试和本地演示内使用。模拟 A 的资格及布局，D 走真实 JDBC 读取和身份过滤器。 */
public final class AgentFixture implements AgentSeatTools.Catalog {
    public static final Instant NOW = Instant.parse("2026-12-27T02:10:00Z");
    public static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    public static final LocalDate DATE = LocalDate.parse("2026-12-27");
    public static final String ROOT = "/api/v1/seatmap/agent-tools/rooms/";
    public static final List<String> ROOMS = List.of("B2-B204", "B2-C201", "B2-A302", "B4-C104",
            "B1-A301", "B3-A103", "B3-B102", "B5-B105", "B2-T101", "B2-T102", "B2-T103", "B2-T104");
    public final AtomicInteger permits = new AtomicInteger();
    public final AtomicInteger catalogs = new AtomicInteger();
    public final JdbcTemplate reader;
    public final JdbcLayoutProjection projection;
    public final JdbcTemplate setup;

    public AgentFixture() {
        String url = "jdbc:h2:mem:agent_" + UUID.randomUUID().toString().replace("-", "");
        String admin = UUID.randomUUID().toString();
        String pass = UUID.randomUUID().toString();
        setup = new JdbcTemplate(new DriverManagerDataSource(url + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", admin));
        setup.execute("""
                CREATE TABLE layout_head (room_id VARCHAR(64) PRIMARY KEY, layout_version INT NOT NULL)
                """);
        setup.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64), layout_version INT, capacity INT,
                    published_at TIMESTAMP(3), PRIMARY KEY(room_id, layout_version))
                """);
        setup.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64), layout_version INT, pos_id VARCHAR(64),
                    row_no INT, col_no INT, x DECIMAL(14,6), y DECIMAL(14,6),
                    PRIMARY KEY(room_id, layout_version, pos_id))
                """);
        setup.execute("""
                CREATE TABLE seat_display_state (room_id VARCHAR(64), layout_version INT, pos_id VARCHAR(64),
                    display_state VARCHAR(24), source VARCHAR(16), last_valid_capture_time TIMESTAMP(3),
                    valid BOOLEAN, invalid_type VARCHAR(24), signal_at TIMESTAMP(3), restricted BOOLEAN,
                    PRIMARY KEY(room_id, layout_version, pos_id))
                """);
        for (String room : ROOMS) {
            if (!room.equals("B3-A103")) {
                seed(room);
            }
        }
        // 仅初始化随机生成的内存库用户，业务读取账户只获得四张表的 SELECT 权限。
        setup.execute("CREATE USER demo_reader PASSWORD '" + pass + "'");
        setup.execute("GRANT SELECT ON layout_head, layout_projection, layout_position, seat_display_state "
                + "TO demo_reader");
        var data = new DriverManagerDataSource(url, "demo_reader", pass);
        reader = new JdbcTemplate(data);
        projection = new JdbcLayoutProjection(reader, new TransactionTemplate(new JdbcTransactionManager(data)));
    }

    public static PublishedLayout layout(String id) {
        var points = IntStream.range(0, 6).mapToObj(i -> new Position("internal-" + i,
                i / 3 + 1, i % 3 + 1, BigDecimal.valueOf(i % 3 + 1), BigDecimal.valueOf(i / 3 + 1))).toList();
        return new PublishedLayout(id, 2, 6, 2, 3, NOW.minusSeconds(3600), points);
    }

    private static LocalDateTime sqlTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private void seed(String id) {
        var published = layout(id);
        setup.update("INSERT INTO layout_head VALUES (?, 2)", id);
        setup.update("INSERT INTO layout_projection VALUES (?, 2, 6, ?)", id, sqlTime(published.publishedAt()));
        var states = List.of("FREE", "FREE", "FREE", "OCCUPIED", "RESERVED_BY_ITEM", "UNCONFIRMED");
        for (int i = 0; i < published.capacity(); i++) {
            Position pos = published.positions().get(i);
            setup.update("INSERT INTO layout_position VALUES (?,2,?,?,?,?,?)",
                    id, pos.posId(), pos.row(), pos.col(), pos.x(), pos.y());
            String state = id.equals("B2-A302") ? "OCCUPIED" : states.get(i);
            Boolean restricted = i == 1;
            if (id.equals("B1-A301") || (id.equals("B2-B204") && i == 2)) {
                restricted = null;
            }
            if (!id.equals("B5-B105")) {
                setup.update("INSERT INTO seat_display_state VALUES (?,2,?,?,'SIMULATED',?,TRUE,NULL,NULL,?)",
                        id, pos.posId(), state, sqlTime(NOW.minusSeconds(id.equals("B2-C201") ? 91 : 15)), restricted);
            }
        }
    }

    public Optional<RoomEligibility> eligibility(RoomSlot query, UUID traceId) {
        permits.incrementAndGet();
        if (!DATE.equals(query.date()) || !List.of("S3", "S4", "3-4").contains(query.slot())
                || !ROOMS.contains(query.roomId())) {
            return Optional.empty();
        }
        if ("B4-C104".equals(query.roomId())) {
            return Optional.of(new RoomEligibility(query.roomId(), DATE, query.slot(), "3-4", "UNAVAILABLE",
                    "CLOSED", "notice-demo", "rule-demo", OffsetDateTime.parse("2026-12-27T10:00:00+08:00"),
                    OffsetDateTime.parse("2026-12-27T12:00:00+08:00")));
        }
        return Optional.of(new RoomEligibility(query.roomId(), DATE, query.slot(), "3-4", "AVAILABLE", null,
                "notice-demo", "rule-demo", OffsetDateTime.parse("2026-12-27T10:00:00+08:00"),
                OffsetDateTime.parse("2026-12-27T12:00:00+08:00")));
    }

    public AgentSeatTools.Resources lookupForAgent(RoomEligibility grant, UUID traceId) {
        catalogs.incrementAndGet();
        String roomId = grant.roomId();
        String buildingId = roomId.substring(0, 2);
        int floor = Character.digit(roomId.charAt(4), 10);
        String roomNo = roomId.substring(3);
        String buildingName = switch (buildingId) {
            case "B1" -> "博学楼1号楼";
            case "B2" -> "博学楼2号楼";
            case "B3" -> "博学楼3号楼";
            case "B4" -> "博学楼4号楼";
            case "B5" -> "博学楼5号楼";
            default -> buildingId;
        };
        var room = new AgentSeatTools.RoomInfo(buildingId, buildingName, floor, roomNo);
        return new AgentSeatTools.Resources(room, false,
                roomId.equals("B3-B102") ? Optional.empty() : Optional.of(layout(roomId)));
    }

    public static SeatMapBearerAuthFilter auth(String token) {
        var identity = new SeatMapAuthProperties.TokenIdentity();
        identity.setOperatorId("demo-search");
        identity.setAllowedRooms(ROOMS);
        identity.setRole("SERVICE_C");
        var properties = new SeatMapAuthProperties();
        properties.getTokens().put(token, identity);
        return new SeatMapBearerAuthFilter(properties);
    }

    public void close() {
        setup.execute("SHUTDOWN");
    }
}
