-- E 模块（campus_governance）测试数据种子脚本
-- 仅用于隔离/测试环境；执行前先完成 database/governance/migration 全部 10 个迁移。
-- 幂等：先按 demo 前缀清理再插入；所有时间均为 UTC；不包含真实学生信息。
-- 执行示例（MySQL 8.0）：
--   mysql --default-character-set=utf8mb4 -h127.0.0.1 -P13306 -u<user> -p campus_governance \
--     < database/governance/testdata/demo_seed_governance.sql

SET NAMES utf8mb4;
SET SESSION time_zone = '+00:00';

START TRANSACTION;

-- 1. 清理本次种子数据（按外键依赖顺序）
DELETE FROM report_snapshot WHERE report_id LIKE 'RPT-DEMO-%';
DELETE FROM report_task WHERE report_id LIKE 'RPT-DEMO-%';
DELETE FROM health_event_log WHERE event_id LIKE 'HE-DEMO-%';
DELETE FROM health_event WHERE event_id LIKE 'HE-DEMO-%';
DELETE FROM ticket_evidence WHERE ticket_no LIKE 'FB-DEMO-%';
DELETE FROM ticket_audit_log WHERE ticket_no LIKE 'FB-DEMO-%';
DELETE FROM ticket_transfer WHERE ticket_no LIKE 'FB-DEMO-%';
DELETE FROM ticket_layout_mapping WHERE ticket_no LIKE 'FB-DEMO-%';
DELETE FROM ticket_relation
 WHERE ticket_no LIKE 'FB-DEMO-%' OR related_ticket_no LIKE 'FB-DEMO-%';
DELETE FROM seat_restriction_case
 WHERE condition_id LIKE 'CASE-DEMO-%' OR ticket_no LIKE 'FB-DEMO-%';
DELETE FROM seat_restriction
 WHERE room_id IN ('B2-B204', 'B2-B205') AND layout_version = 1
   AND pos_id IN ('B2-B204-01', 'B2-B205-02');
DELETE FROM restriction_snapshot_state
 WHERE room_id IN ('B2-B204', 'B2-B205') AND layout_version = 1;
DELETE FROM feedback_ticket WHERE ticket_no LIKE 'FB-DEMO-%';
DELETE FROM idempotency_record WHERE caller_id LIKE 'demo-%';
DELETE FROM outbox_event WHERE trace_id = '550e8400-e29b-41d4-a716-446655440199';
DELETE FROM inbox_event WHERE event_id LIKE 'demo-%';

-- 2. 工单主表（覆盖 PENDING/PROCESSING/REPAIRED/CLOSED、空观测、核实/限制来源）
INSERT INTO feedback_ticket (
    ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
    ticket_status, observed_at, source, handler_id, affects_use, conclusion,
    close_reason, verified_at, closed_at, created_at, updated_at, version, trace_id
) VALUES
('FB-DEMO-0001', 'demo-student-1', 'B2-B204', 1, 'B2-B204-01', 'DAMAGED',
 '桌面边缘破损（种子数据）', 'PENDING', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 '2026-12-20 01:00:00.000', '2026-12-20 01:00:00.000', 1, '550e8400-e29b-41d4-a716-446655440101'),
('FB-DEMO-0002', 'demo-student-2', 'B2-B204', 1, 'B2-B204-02', 'FACILITY',
 '插座无电（种子数据）', 'PROCESSING', '2026-12-20 01:05:00.000', 'SIMULATED', 'demo-admin',
 NULL, NULL, NULL, NULL, NULL, '2026-12-20 01:05:00.000', '2026-12-20 01:06:00.000', 2,
 '550e8400-e29b-41d4-a716-446655440102'),
('FB-DEMO-0003', 'demo-student-3', 'B2-B204', 1, 'B2-B204-01', 'DAMAGED',
 '座椅松动（种子数据）', 'PROCESSING', '2026-12-20 01:10:00.000', 'SIMULATED', 'demo-admin',
 1, '核实为影响使用的损坏，已暂停推荐', NULL, '2026-12-20 01:30:00.000', NULL,
 '2026-12-20 01:10:00.000', '2026-12-20 01:30:00.000', 3, '550e8400-e29b-41d4-a716-446655440103'),
('FB-DEMO-0004', 'demo-student-4', 'B2-B205', 1, 'B2-B205-02', 'FACILITY',
 '灯具故障（种子数据）', 'REPAIRED', '2026-12-20 02:00:00.000', 'SIMULATED', 'demo-admin',
 1, '已核实并更换灯具', NULL, '2026-12-20 02:05:00.000', NULL,
 '2026-12-20 02:00:00.000', '2026-12-20 02:30:00.000', 4, '550e8400-e29b-41d4-a716-446655440104'),
('FB-DEMO-0005', 'demo-student-5', 'B2-B206', 1, 'B2-B206-01', 'STATE_MISMATCH',
 '显示为空闲但现场有人（种子数据）', 'CLOSED', '2026-12-20 02:10:00.000', 'SIMULATED', 'demo-admin',
 0, '核实不影响使用，已关闭', '非真实故障，关闭', '2026-12-20 02:15:00.000', '2026-12-20 02:20:00.000',
 '2026-12-20 02:10:00.000', '2026-12-20 02:20:00.000', 3, '550e8400-e29b-41d4-a716-446655440105'),
('FB-DEMO-0006', 'demo-student-1', 'B2-B204', 1, 'B2-B204-01', 'DAMAGED',
 '同一座位重复反馈（种子数据）', 'MANUAL_REVIEW', '2026-12-20 01:20:00.000', 'SIMULATED', NULL,
 NULL, NULL, NULL, NULL, NULL, '2026-12-20 01:20:00.000', '2026-12-20 01:20:00.000', 1,
 '550e8400-e29b-41d4-a716-446655440106');

-- 3. 工单审计与证据
INSERT INTO ticket_audit_log (
    ticket_no, operator_id, action, before_status, after_status, before_snapshot,
    after_snapshot, conclusion, occurred_at, trace_id
) VALUES
('FB-DEMO-0003', 'demo-student-3', 'CREATE', NULL, 'PENDING', NULL,
 '{"ticketNo":"FB-DEMO-0003","status":"PENDING"}', '提交反馈', '2026-12-20 01:10:00.000',
 '550e8400-e29b-41d4-a716-446655440103'),
('FB-DEMO-0003', 'demo-admin', 'ACCEPT', 'PENDING', 'PROCESSING', NULL,
 '{"ticketNo":"FB-DEMO-0003","status":"PROCESSING"}', '受理工单', '2026-12-20 01:25:00.000',
 '550e8400-e29b-41d4-a716-446655440103'),
('FB-DEMO-0003', 'demo-admin', 'VERIFY', 'PROCESSING', 'PROCESSING', NULL,
 '{"ticketNo":"FB-DEMO-0003","affectsUse":true}', '核实损坏且影响使用', '2026-12-20 01:30:00.000',
 '550e8400-e29b-41d4-a716-446655440103'),
('FB-DEMO-0004', 'demo-admin', 'REPAIR', 'PROCESSING', 'REPAIRED', NULL,
 '{"ticketNo":"FB-DEMO-0004","status":"REPAIRED"}', '确认修复', '2026-12-20 02:30:00.000',
 '550e8400-e29b-41d4-a716-446655440104'),
('FB-DEMO-0005', 'demo-admin', 'CLOSE', 'PROCESSING', 'CLOSED', NULL,
 '{"ticketNo":"FB-DEMO-0005","status":"CLOSED"}', '非真实故障，关闭', '2026-12-20 02:20:00.000',
 '550e8400-e29b-41d4-a716-446655440105');

INSERT INTO ticket_evidence (
    ticket_no, audit_id, evidence_type, description, object_key, file_hash,
    source_reference, uploader_id, created_at
) VALUES
('FB-DEMO-0003', NULL, 'PHOTO', '损坏照片证据（种子数据，占位键）',
 'demo/evidence/B2-B204-01.jpg',
 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
 '{"source":"seed","note":"placeholder-demo"}', 'demo-admin', '2026-12-20 01:29:00.000'),
('FB-DEMO-0004', NULL, 'NOTE', '维修完成说明（种子数据）', NULL, NULL,
 NULL, 'demo-admin', '2026-12-20 02:29:00.000');

-- 4. 公告错误移交、布局映射、重复关联
INSERT INTO ticket_transfer (
    ticket_no, room_id, target_date, slot, notice_version, transfer_reason,
    sender_id, receiver_id, transfer_status, transferred_at, received_at,
    result, new_notice_version, completed_at, version, expected_ticket_version
) VALUES
('FB-DEMO-0002', 'B2-B204', '2026-12-20', '3-4', '20261220-1',
 '公告显示空闲与现场不一致（种子数据）', 'demo-admin', NULL, 'PENDING',
 '2026-12-20 01:15:00.000', NULL, NULL, NULL, NULL, 2, 2);

INSERT INTO ticket_layout_mapping (
    ticket_no, room_id, old_layout_version, old_pos_id, new_layout_version,
    new_pos_id, mapping_status, mapping_basis, reviewer_id, created_at, reviewed_at
) VALUES
('FB-DEMO-0006', 'B2-B204', 1, 'B2-B204-01', 2, NULL, 'PENDING',
 '布局升级后位置映射不可靠，待人工复核（种子数据）', NULL,
 '2026-12-20 01:25:00.000', NULL);

INSERT INTO ticket_relation (
    ticket_no, related_ticket_no, relation_type, relation_status, reason,
    operator_id, created_at, confirmed_at
) VALUES
('FB-DEMO-0001', 'FB-DEMO-0006', 'SAME_SEAT_SAME_TYPE', 'PENDING',
 '同教室同布局同位置同类型且在关联时间窗内（种子数据）', NULL,
 '2026-12-20 01:21:00.000', NULL);

-- 5. 限制聚合、故障项与快照水位
INSERT INTO seat_restriction (
    room_id, layout_version, pos_id, restricted, active_case_count, reason,
    last_ticket_no, updated_at, version
) VALUES
('B2-B204', 1, 'B2-B204-01', 1, 1, '存在生效故障项（种子数据）', 'FB-DEMO-0003',
 '2026-12-20 01:30:00.000', 2),
('B2-B205', 1, 'B2-B205-02', 0, 0, '故障已修复解除（种子数据）', 'FB-DEMO-0004',
 '2026-12-20 02:30:00.000', 2);

INSERT INTO seat_restriction_case (
    condition_id, ticket_no, room_id, layout_version, pos_id, fault_type, reason,
    restricted, verifier_id, verified_at, repair_confirmed_by, repaired_at, version
) VALUES
('CASE-DEMO-001', 'FB-DEMO-0003', 'B2-B204', 1, 'B2-B204-01', 'DAMAGED',
 '核实损坏影响使用（种子数据）', 1, 'demo-admin', '2026-12-20 01:30:00.000', NULL, NULL, 1),
('CASE-DEMO-002', 'FB-DEMO-0004', 'B2-B205', 1, 'B2-B205-02', 'FACILITY',
 '已修复并解除（种子数据）', 0, 'demo-admin', '2026-12-20 02:05:00.000', 'demo-admin',
 '2026-12-20 02:30:00.000', 2);

INSERT INTO restriction_snapshot_state (
    room_id, layout_version, snapshot_version, updated_at
) VALUES
('B2-B204', 1, 3, '2026-12-20 01:30:00.000'),
('B2-B205', 1, 5, '2026-12-20 02:30:00.000');

-- 6. 健康事件与日志
INSERT INTO health_event (
    event_id, source_module, health_type, scope_key, scope, room_id, severity,
    status, occurred_at, detected_at, last_valid_at, recovered_at, trace_id, version
) VALUES
('HE-DEMO-001', 'B', 'STREAM_STOP', 'room:B2-101',
 '{"roomId":"B2-101","cameraId":"CAM-01"}', 'B2-101', 'HIGH', 'OPEN',
 '2026-12-20 01:10:00.000', '2026-12-20 01:10:02.000', '2026-12-20 01:09:30.000', NULL,
 '550e8400-e29b-41d4-a716-446655440107', 1),
('HE-DEMO-002', 'A', 'NOTICE_EXPIRED', 'date:2026-12-20:3-4',
 '{"date":"2026-12-20","periodPair":"3-4"}', NULL, 'MEDIUM', 'RECOVERED',
 '2026-12-20 01:15:00.000', '2026-12-20 01:15:03.000', '2026-12-20 01:14:50.000',
 '2026-12-20 01:40:00.000', '550e8400-e29b-41d4-a716-446655440108', 2);

INSERT INTO health_event_log (
    event_id, action, operator_id, evidence, before_status, after_status, occurred_at, trace_id
) VALUES
('HE-DEMO-001', 'DETECT', 'SYSTEM_E',
 '{"sourceModule":"B","healthType":"STREAM_STOP","note":"seed"}', NULL, 'OPEN',
 '2026-12-20 01:10:02.000', '550e8400-e29b-41d4-a716-446655440107'),
('HE-DEMO-002', 'DETECT', 'SYSTEM_E',
 '{"sourceModule":"A","healthType":"NOTICE_EXPIRED","note":"seed"}', NULL, 'OPEN',
 '2026-12-20 01:15:03.000', '550e8400-e29b-41d4-a716-446655440108'),
('HE-DEMO-002', 'RECOVER', 'SYSTEM_E',
 '{"sourceModule":"A","healthType":"RECOVERED","note":"seed"}', 'OPEN', 'RECOVERED',
 '2026-12-20 01:40:00.000', '550e8400-e29b-41d4-a716-446655440108');

-- 7. 运营报告任务与快照
INSERT INTO report_task (
    report_id, requester_id, report_scope, template_version, status, snapshot_at,
    object_key, file_hash, error_message, created_at, started_at, finished_at, version
) VALUES
('RPT-DEMO-001', 'demo-admin',
 '{"from":"2026-12-20T00:00:00Z","to":"2026-12-20T23:59:59Z","roomId":"B2-B204","prompt":null}',
 'V1', 'SUCCESS', '2026-12-20 03:00:00.000', 'demo/report/RPT-DEMO-001.docx',
 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb', NULL,
 '2026-12-20 02:55:00.000', '2026-12-20 02:55:01.000', '2026-12-20 03:00:01.000', 2);

INSERT INTO report_snapshot (
    report_id, snapshot_at, statistics, source_records, missing_data_notes,
    snapshot_hash, created_at
) VALUES
('RPT-DEMO-001', '2026-12-20 03:00:00.000',
 '{"tickets":{"total":3,"byStatus":{"PENDING":0,"PROCESSING":2,"MANUAL_REVIEW":1,"REPAIRED":0,"CLOSED":0}},"healthEvents":{"total":1}}',
 '{"note":"seed snapshot source records"}', '[]',
 'cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc', '2026-12-20 03:00:00.000');

-- 8. 幂等、Outbox、Inbox 支撑样例
INSERT INTO idempotency_record (
    caller_id, operation, idempotency_key, request_hash, response_data, created_at, expires_at
) VALUES
('demo-student-1', 'POST:feedbacks', 'demo-idem-001',
 'dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd',
 '{"ticketNo":"FB-DEMO-0001","status":"PENDING"}', '2026-12-20 01:00:00.000', NULL);

INSERT INTO outbox_event (
    event_id, event_type, aggregate_key, aggregate_version, topic, payload,
    status, retry_count, next_retry_at, lease_until, lease_token, last_error,
    created_at, published_at, trace_id
) VALUES
('550e8400-e29b-41d4-a716-446655440199', 'restriction.changed',
 'B2-B204:1:B2-B204-01', 2, 'campus.restriction.changed.v1',
 '{"roomId":"B2-B204","layoutVersion":1,"posId":"B2-B204-01","restricted":true,"reason":"种子数据","verifiedAt":"2026-12-20T01:30:00Z","ticketNo":"FB-DEMO-0003","snapshotVersion":3}',
 'PENDING', 0, '2026-12-20 01:30:00.000', NULL, NULL, NULL,
 '2026-12-20 01:30:00.000', NULL, '550e8400-e29b-41d4-a716-446655440199');

INSERT INTO inbox_event (
    consumer_group, source_module, event_id, event_type, aggregate_key,
    aggregate_version, occurred_at, processed_at
) VALUES
('campus-e-governance-v1', 'B', 'demo-inbox-001', 'monitor.invalid',
 'room:B2-102', 1, '2026-12-20 01:12:00.000', '2026-12-20 01:12:01.000');

COMMIT;

-- 验证样例（只读）：
-- SELECT ticket_no, ticket_status, problem_type FROM feedback_ticket WHERE ticket_no LIKE 'FB-DEMO-%';
-- SELECT room_id, layout_version, pos_id, restricted, active_case_count FROM seat_restriction ORDER BY room_id;
-- SELECT event_id, status, health_type FROM health_event WHERE event_id LIKE 'HE-DEMO-%';
-- SELECT report_id, status, object_key FROM report_task WHERE report_id LIKE 'RPT-DEMO-%';
