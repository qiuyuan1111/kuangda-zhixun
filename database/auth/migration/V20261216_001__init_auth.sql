-- MySQL 8; proposed schema campus_auth; execute only after review.
CREATE TABLE auth_user (user_id CHAR(36) PRIMARY KEY, username VARCHAR(64) NOT NULL UNIQUE, password_hash VARCHAR(100) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE, auth_version BIGINT UNSIGNED NOT NULL DEFAULT 1, created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6));
CREATE TABLE auth_role (role_code VARCHAR(32) PRIMARY KEY);
CREATE TABLE auth_user_role (user_id CHAR(36) NOT NULL, role_code VARCHAR(32) NOT NULL, PRIMARY KEY(user_id,role_code), FOREIGN KEY(user_id) REFERENCES auth_user(user_id), FOREIGN KEY(role_code) REFERENCES auth_role(role_code));
CREATE TABLE auth_session (session_id CHAR(36) PRIMARY KEY, user_id CHAR(36) NOT NULL, expires_at DATETIME(6) NOT NULL, revoked_at DATETIME(6), FOREIGN KEY(user_id) REFERENCES auth_user(user_id), INDEX(user_id,expires_at));
CREATE TABLE refresh_token (token_hash BINARY(32) PRIMARY KEY, session_id CHAR(36) NOT NULL, expires_at DATETIME(6) NOT NULL, used_at DATETIME(6), FOREIGN KEY(session_id) REFERENCES auth_session(session_id), INDEX(session_id));
CREATE TABLE service_client (client_id VARCHAR(64) PRIMARY KEY, secret_hash VARCHAR(100) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE, scopes JSON NOT NULL, audiences JSON NOT NULL);
CREATE TABLE auth_audit (audit_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, actor_id VARCHAR(64), action VARCHAR(64) NOT NULL, outcome VARCHAR(32) NOT NULL, trace_id CHAR(36) NOT NULL, occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), INDEX(trace_id), INDEX(occurred_at));
INSERT INTO auth_role VALUES ('STUDENT'),('RESOURCE_ADMIN'),('MONITOR_ADMIN'),('GOVERNANCE_ADMIN'),('COLLECTOR'),('EXTERNAL');
