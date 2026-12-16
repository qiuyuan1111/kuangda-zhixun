ALTER TABLE monitoring_event ADD COLUMN event_uuid CHAR(36) NULL, ADD COLUMN payload JSON NULL;
UPDATE monitoring_event SET event_uuid=UUID() WHERE event_uuid IS NULL;
ALTER TABLE monitoring_event MODIFY event_uuid CHAR(36) NOT NULL DEFAULT (UUID()), ADD UNIQUE KEY uk_monitor_event_uuid (event_uuid);
