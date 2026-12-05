package com.ai2b.crypto.provider;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

final class ScanWatchlist {
    static final int MAX_ENABLED = 16;
    private static final int MAX_ENTRIES = 100;
    private static final Pattern SYMBOL_ID = Pattern.compile("[A-Za-z0-9_.-]{1,80}");

    record Entry(String symbol, Boolean enabled) {}
    record Config(long version, List<Entry> entries) {
        List<String> enabledSymbols() {
            return entries.stream().filter(entry -> entry.enabled()).map(Entry::symbol).toList();
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final List<Entry> initial;

    ScanWatchlist(JdbcTemplate jdbc, ObjectMapper mapper, List<String> initialSymbols) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        initial = initialSymbols.stream().map(symbol -> new Entry(symbol, true)).toList();
        if (initial.isEmpty() || !valid(initial)) {
            throw new IllegalArgumentException("COINALYZE_SYMBOLS 需要 1 至 16 个有效合约 ID");
        }
    }

    Config read() {
        var existing = query();
        if (!existing.isEmpty()) return existing.getFirst();
        jdbc.update("""
                INSERT INTO market_scan_watchlist (id, version_number, entries_json) VALUES (1, 0, ?)
                ON DUPLICATE KEY UPDATE version_number = market_scan_watchlist.version_number
                """, encode(initial));
        return query().getFirst();
    }

    Config save(Config update, Set<String> catalogSymbols) {
        if (update.entries() == null || !valid(update.entries())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "扫描名单无效，最多启用 16 个合约");
        }
        Config current = read();
        Set<String> known = new HashSet<>(catalogSymbols);
        current.entries().forEach(entry -> known.add(entry.symbol()));
        if (update.entries().stream().anyMatch(entry -> !known.contains(entry.symbol()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请从支持 5 分钟 K 线的 USDT 永续合约目录中添加");
        }
        int changed = jdbc.update("""
                UPDATE market_scan_watchlist SET version_number=version_number+1, entries_json=?
                WHERE id=1 AND version_number=?
                """, encode(update.entries()), update.version());
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "扫描名单已变更，请重新加载");
        return new Config(update.version() + 1, List.copyOf(update.entries()));
    }

    private List<Config> query() {
        return jdbc.query("SELECT version_number, entries_json FROM market_scan_watchlist WHERE id=1",
                (row, index) -> new Config(row.getLong(1), decode(row.getString(2))));
    }

    private static boolean valid(List<Entry> entries) {
        if (entries.size() > MAX_ENTRIES) return false;
        Set<String> unique = new HashSet<>();
        int enabled = 0;
        for (Entry entry : entries) {
            if (entry == null || entry.symbol() == null || entry.enabled() == null
                    || !SYMBOL_ID.matcher(entry.symbol()).matches() || !unique.add(entry.symbol())) return false;
            if (entry.enabled()) enabled++;
        }
        return enabled <= MAX_ENABLED;
    }

    private String encode(List<Entry> entries) {
        try {
            return mapper.writeValueAsString(entries);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("扫描名单无法序列化", error);
        }
    }

    private List<Entry> decode(String json) {
        try {
            return mapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("扫描名单格式异常", error);
        }
    }
}
