-- Initial schema for the first release.
/*! CREATE DATABASE IF NOT EXISTS `ai2b` CHARACTER SET utf8mb4 */;
/*! USE `ai2b` */;

CREATE TABLE integration_config (
    kind VARCHAR(16) NOT NULL PRIMARY KEY,
    version_number BIGINT NOT NULL,
    enabled BOOLEAN NOT NULL,
    settings_json TEXT NOT NULL,
    secret_value TEXT,
    updated_at DATETIME(3) NOT NULL
);
CREATE TABLE integration_audit (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    kind VARCHAR(16) NOT NULL,
    action VARCHAR(32) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    detail VARCHAR(256) NOT NULL,
    created_at DATETIME(3) NOT NULL
);
CREATE INDEX idx_integration_audit ON integration_audit(created_at);

CREATE TABLE market_provider_snapshot (
    feed VARCHAR(48) PRIMARY KEY,
    collected_at TIMESTAMP(6) NOT NULL,
    payload MEDIUMTEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS market_scan_watchlist (
    id INT NOT NULL PRIMARY KEY,
    version_number BIGINT NOT NULL,
    entries_json TEXT NOT NULL
);

CREATE TABLE market_signal_history (
    symbol VARCHAR(80) NOT NULL,
    rule_version INT NOT NULL,
    window_epoch BIGINT NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    evaluated_epoch BIGINT NOT NULL,
    result_json TEXT NOT NULL,
    ingest_id VARCHAR(36),
    PRIMARY KEY (symbol, rule_version, window_epoch)
);
CREATE INDEX idx_market_signal_window ON market_signal_history(window_epoch, symbol);

CREATE TABLE signal_telegram_outbox (
    symbol VARCHAR(80) NOT NULL,
    rule_version INT NOT NULL,
    window_epoch BIGINT NOT NULL,
    config_version BIGINT NOT NULL,
    message_text TEXT NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_epoch BIGINT NOT NULL,
    updated_epoch BIGINT NOT NULL,
    lease_until_epoch BIGINT,
    lease_token VARCHAR(36),
    provider_message_id VARCHAR(80),
    detail VARCHAR(200),
    PRIMARY KEY (symbol, rule_version, window_epoch),
    CONSTRAINT fk_signal_telegram_history FOREIGN KEY (symbol, rule_version, window_epoch)
        REFERENCES market_signal_history(symbol, rule_version, window_epoch)
);
CREATE INDEX idx_signal_telegram_due ON signal_telegram_outbox(status, next_attempt_epoch);

INSERT INTO integration_config VALUES ('TELEGRAM',0,FALSE,'{"chatId":"","minimumSeverity":"P1","includeEvidence":true}',NULL,CURRENT_TIMESTAMP);
INSERT INTO integration_config VALUES ('AI',0,FALSE,'{"baseUrl":"https://api.openai.com/v1","model":"","temperature":"0.2","maxTokens":"1024"}',NULL,CURRENT_TIMESTAMP);
