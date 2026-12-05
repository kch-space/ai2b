CREATE TABLE market_signal_history (
    symbol VARCHAR(80) NOT NULL,
    rule_version INT NOT NULL,
    window_epoch BIGINT NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    evaluated_epoch BIGINT NOT NULL,
    result_json TEXT NOT NULL,
    PRIMARY KEY (symbol, rule_version, window_epoch)
);
CREATE INDEX idx_market_signal_window ON market_signal_history(window_epoch, symbol);
