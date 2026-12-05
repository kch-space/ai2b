CREATE TABLE market_provider_snapshot (
    feed VARCHAR(48) PRIMARY KEY,
    collected_at TIMESTAMP(6) NOT NULL,
    payload MEDIUMTEXT NOT NULL
);
