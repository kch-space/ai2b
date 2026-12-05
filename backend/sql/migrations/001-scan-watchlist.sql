-- Run against the existing ai2b database before starting the updated backend.
CREATE TABLE IF NOT EXISTS market_scan_watchlist (
    id INT NOT NULL PRIMARY KEY,
    version_number BIGINT NOT NULL,
    entries_json TEXT NOT NULL
);
