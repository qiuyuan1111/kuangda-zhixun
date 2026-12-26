-- campus_governance only; Flyway target schema pre-created by administrator.

-- UTC connection; MySQL 8.0.17+.
-- NFR-E-001 / E-API-08 & E-API-19: indexes supporting admin ticket list ordering
-- (created_at DESC, ticket_no DESC) and problem type aggregation without full-table filesort.

ALTER TABLE feedback_ticket
  ADD KEY idx_ft_created (created_at, ticket_no),
  ADD KEY idx_ft_type (problem_type, created_at, ticket_no);
