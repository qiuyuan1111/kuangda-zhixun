-- Run preflight first; stop if any value exceeds 36 characters.
ALTER TABLE ticket_transfer MODIFY notice_version VARCHAR(36) NOT NULL COMMENT 'Original A notice version', MODIFY new_notice_version VARCHAR(36) NULL COMMENT 'Corrected A notice version';
