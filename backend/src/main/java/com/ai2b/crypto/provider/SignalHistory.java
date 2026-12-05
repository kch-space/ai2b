package com.ai2b.crypto.provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class SignalHistory {
    record Entry(ProviderSignal signal, Instant evaluatedAt) {}
    record Page(List<Entry> items, long total, List<String> symbols) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    SignalHistory(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional
    public void record(List<ProviderSignal> signals, Instant evaluatedAt) {
        var rows = signals.stream().map(signal -> new Object[] {signal.symbol(), signal.ruleVersion(),
                signal.windowStart().getEpochSecond(), signal.outcome(), evaluatedAt.getEpochSecond(), encode(signal)}).toList();
        jdbc.batchUpdate("""
                INSERT INTO market_signal_history (symbol, rule_version, window_epoch, outcome, evaluated_epoch, result_json)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE evaluated_epoch = market_signal_history.evaluated_epoch
                """, rows);
    }

    @Transactional(readOnly = true)
    public Page page(String symbol, String outcome, Instant from, Instant to, int page, int size) {
        String where = " WHERE window_epoch >= ? AND window_epoch < ?";
        var args = new ArrayList<Object>(List.of(from.getEpochSecond(), to.getEpochSecond()));
        if (!symbol.isEmpty()) {
            where += " AND symbol = ?";
            args.add(symbol);
        }
        if (!outcome.isEmpty()) {
            where += " AND outcome = ?";
            args.add(outcome);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM market_signal_history" + where, Long.class, args.toArray());
        args.add(size);
        args.add((page - 1) * size);
        var items = jdbc.query("SELECT result_json, evaluated_epoch FROM market_signal_history" + where
                + " ORDER BY window_epoch DESC, symbol, rule_version DESC LIMIT ? OFFSET ?", (row, index) ->
                new Entry(decode(row.getString("result_json")), Instant.ofEpochSecond(row.getLong("evaluated_epoch"))),
                args.toArray());
        var symbols = jdbc.queryForList("SELECT DISTINCT symbol FROM market_signal_history ORDER BY symbol", String.class);
        return new Page(items, total, symbols);
    }

    private String encode(ProviderSignal signal) {
        try {
            return mapper.writeValueAsString(signal);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("信号证据无法序列化", error);
        }
    }

    private ProviderSignal decode(String json) {
        try {
            return mapper.readValue(json, ProviderSignal.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("信号证据格式异常", error);
        }
    }
}
