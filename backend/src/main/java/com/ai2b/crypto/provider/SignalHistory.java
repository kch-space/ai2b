package com.ai2b.crypto.provider;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;

import com.ai2b.crypto.integration.IntegrationException;
import com.ai2b.crypto.integration.IntegrationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class SignalHistory {
    record Delivery(String status, int attempts, Instant updatedAt, String messageId, String detail) {}
    record Entry(ProviderSignal signal, Instant evaluatedAt, Delivery delivery) {}
    record Page(List<Entry> items, long total, List<String> symbols) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final IntegrationService integrations;

    SignalHistory(JdbcTemplate jdbc, ObjectMapper mapper, IntegrationService integrations) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.integrations = integrations;
    }

    @Transactional
    public void record(List<ProviderSignal> signals, Instant evaluatedAt) {
        recordSignals(signals, evaluatedAt, null);
    }

    @Transactional
    public boolean recordNotificationTest(ProviderSignal signal, Instant evaluatedAt, long configVersion) {
        return recordSignals(List.of(signal), evaluatedAt, configVersion) == 1;
    }

    long notificationTestConfigVersion() {
        var config = integrations.config("TELEGRAM");
        if (!telegramReady(config)) throw new IntegrationException(409, "请先启用 Telegram 实时通知并选择 P1 及以上");
        return config.version();
    }

    private static boolean telegramReady(IntegrationService.Config config) {
        return config != null && config.enabled() && config.hasSecret()
                && "P1".equals(config.settings().get("minimumSeverity"))
                && !IntegrationService.text(config.settings(), "chatId").isEmpty();
    }

    private int recordSignals(List<ProviderSignal> signals, Instant evaluatedAt, Long testConfigVersion) {
        if (signals.isEmpty()) return 0;
        String ingestId = UUID.randomUUID().toString();
        long now = evaluatedAt.getEpochSecond();
        boolean hasFreshMatch = signals.stream().anyMatch(signal -> freshMatch(signal, evaluatedAt));
        var config = hasFreshMatch ? integrations.lockTelegramConfig() : null;
        if (testConfigVersion != null && (!telegramReady(config) || config.version() != testConfigVersion)) return 0;
        var rows = signals.stream().map(signal -> new Object[] {signal.symbol(), signal.ruleVersion(),
                signal.windowStart().getEpochSecond(), signal.outcome(), now, encode(signal), ingestId}).toList();
        jdbc.batchUpdate("""
                INSERT INTO market_signal_history (symbol, rule_version, window_epoch, outcome, evaluated_epoch, result_json, ingest_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE evaluated_epoch = market_signal_history.evaluated_epoch
                """, rows);
        if (!telegramReady(config)) return 0;
        int queued = 0;
        for (ProviderSignal signal : signals) {
            if (!freshMatch(signal, evaluatedAt)) continue;
            queued += jdbc.update("""
                    INSERT INTO signal_telegram_outbox (symbol, rule_version, window_epoch, config_version,
                        message_text, status, next_attempt_epoch, updated_epoch)
                    SELECT symbol, rule_version, window_epoch, ?, ?, 'PENDING', ?, ?
                    FROM market_signal_history
                    WHERE symbol=? AND rule_version=? AND window_epoch=? AND ingest_id=?
                    """, config.version(), telegramMessage(signal, config), now, now, signal.symbol(),
                    signal.ruleVersion(), signal.windowStart().getEpochSecond(), ingestId);
        }
        return queued;
    }

    private boolean freshMatch(ProviderSignal signal, Instant evaluatedAt) {
        return signal.outcome().equals("MATCH")
                && signal.windowStart().getEpochSecond() == ProviderSignal.latestClosedWindow(evaluatedAt);
    }

    private String telegramMessage(ProviderSignal signal, IntegrationService.Config config) {
        boolean test = signal.ruleVersion() == NotificationTest.RULE_VERSION;
        String title = test ? "ai2b · Telegram 通知测试\n" : "ai2b · P1 放量与 OI 异动\n";
        String message = title + signal.symbol()
                + (test ? " · 限时测试" : " · 规则 v" + signal.ruleVersion()) + "\n窗口起点（UTC）" + signal.windowStart();
        if (!Boolean.TRUE.equals(config.settings().get("includeEvidence"))) return message;
        return message + "\n成交量倍数 " + signal.relativeVolume() + "×\nOI 变化 "
                + new BigDecimal(signal.oiChangeRatio()).movePointRight(2).stripTrailingZeros().toPlainString() + "%";
    }

    @Transactional(readOnly = true)
    public Page page(String symbol, String outcome, Instant from, Instant to, int page, int size) {
        String where = " WHERE s.window_epoch >= ? AND s.window_epoch < ?";
        var args = new ArrayList<Object>(List.of(from.getEpochSecond(), to.getEpochSecond()));
        if (!symbol.isEmpty()) {
            where += " AND s.symbol = ?";
            args.add(symbol);
        }
        if (!outcome.isEmpty()) {
            where += " AND s.outcome = ?";
            args.add(outcome);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM market_signal_history s" + where, Long.class, args.toArray());
        args.add(size);
        args.add((page - 1) * size);
        var items = jdbc.query("""
                SELECT s.result_json, s.evaluated_epoch, d.status, d.attempts, d.updated_epoch,
                    d.provider_message_id, d.detail
                FROM market_signal_history s
                LEFT JOIN signal_telegram_outbox d ON s.symbol=d.symbol
                    AND s.rule_version=d.rule_version AND s.window_epoch=d.window_epoch
                """ + where + " ORDER BY s.window_epoch DESC, s.symbol, s.rule_version DESC LIMIT ? OFFSET ?",
                (row, index) -> {
                    String status = row.getString("status");
                    Delivery delivery = status == null ? null : new Delivery(status, row.getInt("attempts"),
                            Instant.ofEpochSecond(row.getLong("updated_epoch")), row.getString("provider_message_id"),
                            row.getString("detail"));
                    return new Entry(decode(row.getString("result_json")),
                            Instant.ofEpochSecond(row.getLong("evaluated_epoch")), delivery);
                }, args.toArray());
        var symbols = jdbc.queryForList("SELECT DISTINCT symbol FROM market_signal_history ORDER BY symbol", String.class);
        return new Page(items, total, symbols);
    }

    public String analysisEvidence(String symbol, int ruleVersion, Instant windowStart) {
        if (symbol == null || symbol.isBlank() || symbol.length() > 80 || ruleVersion < 1
                || windowStart == null || windowStart.getNano() != 0 || ruleVersion == NotificationTest.RULE_VERSION) {
            throw new IntegrationException(400, "无效的信号标识");
        }
        ProviderSignal signal = jdbc.query("""
                SELECT result_json FROM market_signal_history
                WHERE symbol=? AND rule_version=? AND window_epoch=?
                """, (row, index) -> decode(row.getString("result_json")),
                symbol, ruleVersion, windowStart.getEpochSecond()).stream().findFirst()
                .orElseThrow(() -> new IntegrationException(404, "未找到已保存的信号"));
        if (signal.evidence() == null || "UNKNOWN".equals(signal.outcome())) {
            throw new IntegrationException(409, "该信号缺少有效观测数据");
        }
        return encode(signal);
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
