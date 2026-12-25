package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.TicketRelation;
import cn.edu.cumt.campus.governance.domain.port.RelationRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@Repository
public class JdbcRelationRepository implements RelationRepository {

    private static final String RELATION_COLUMNS = """
            relation_id, ticket_no, related_ticket_no, relation_type, relation_status, reason,
            operator_id, created_at, confirmed_at
            """;

    private static final RowMapper<TicketRelation> RELATION_MAPPER = (rs, rowNum) -> new TicketRelation(
            rs.getLong("relation_id"),
            rs.getString("ticket_no"),
            rs.getString("related_ticket_no"),
            rs.getString("relation_type"),
            rs.getString("relation_status"),
            rs.getString("reason"),
            rs.getString("operator_id"),
            instant(rs.getObject("created_at", LocalDateTime.class)),
            instant(rs.getObject("confirmed_at", LocalDateTime.class)));

    private final JdbcTemplate jdbcTemplate;

    public JdbcRelationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<String> findCandidateTicketNos(
            String ticketNo,
            String roomId,
            long layoutVersion,
            String posId,
            String problemType,
            Instant from,
            Instant to
    ) {
        return jdbcTemplate.query("""
                        SELECT ticket_no
                        FROM feedback_ticket
                        WHERE ticket_no <> ?
                          AND room_id = ?
                          AND layout_version = ?
                          AND pos_id = ?
                          AND problem_type = ?
                          AND created_at >= ?
                          AND created_at <= ?
                        ORDER BY ticket_no ASC
                        """,
                (rs, rowNum) -> rs.getString("ticket_no"),
                ticketNo, roomId, layoutVersion, posId, problemType,
                toUtcDateTime(from), toUtcDateTime(to));
    }

    @Override
    public void insertPendingIfAbsent(
            String ticketNo,
            String relatedTicketNo,
            String relationType,
            String reason,
            Instant createdAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO ticket_relation
                            (ticket_no, related_ticket_no, relation_type, relation_status, reason, created_at)
                        SELECT ?, ?, ?, 'PENDING', ?, ?
                        WHERE NOT EXISTS (
                            SELECT 1 FROM ticket_relation WHERE ticket_no = ? AND related_ticket_no = ?
                        )
                        """,
                ticketNo, relatedTicketNo, relationType, reason, toUtcDateTime(createdAt),
                ticketNo, relatedTicketNo);
    }

    @Override
    public List<TicketRelation> findRelationsForTicket(String ticketNo) {
        return jdbcTemplate.query(
                "SELECT " + RELATION_COLUMNS
                        + " FROM ticket_relation WHERE ticket_no = ? OR related_ticket_no = ?"
                        + " ORDER BY relation_id ASC",
                RELATION_MAPPER,
                ticketNo, ticketNo);
    }

    @Override
    public Optional<TicketRelation> findRelationForUpdate(long relationId) {
        List<TicketRelation> rows = jdbcTemplate.query(
                "SELECT " + RELATION_COLUMNS + " FROM ticket_relation WHERE relation_id = ? FOR UPDATE",
                RELATION_MAPPER,
                relationId);
        return rows.stream().findFirst();
    }

    @Override
    public boolean decideRelation(long relationId, String status, String operatorId, Instant confirmedAt) {
        int rows = jdbcTemplate.update("""
                        UPDATE ticket_relation
                        SET relation_status = ?, operator_id = ?, confirmed_at = ?
                        WHERE relation_id = ? AND relation_status = 'PENDING'
                        """,
                status, operatorId, toUtcDateTime(confirmedAt), relationId);
        return rows == 1;
    }

    private static Instant instant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
