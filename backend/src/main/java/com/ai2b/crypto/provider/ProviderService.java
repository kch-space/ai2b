package com.ai2b.crypto.provider;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import com.ai2b.crypto.integration.IntegrationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import okhttp3.HttpUrl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class ProviderService {
    static final String COINS = "coins";
    static final String COVERAGE = "future-markets";
    static final String CANDLES = "ohlcv-history";
    static final String OPEN_INTEREST = "open-interest-history";
    static final List<String> HISTORY = List.of(CANDLES, OPEN_INTEREST, "funding-rate-history",
            "long-short-ratio-history", "liquidation-history");
    private static final int MAX_AUXILIARY_SYMBOLS = 12;
    private static final int COINALYZE_CALLS_PER_MINUTE = 40;
    private static final HttpUrl GECKO = HttpUrl.get("https://api.coingecko.com/api/v3/coins/markets");
    private static final HttpUrl COINALYZE = HttpUrl.get("https://api.coinalyze.net/v1/");
    private static final Set<String> WATCHED_ASSETS = Set.of("BTC", "ETH", "BTW", "ARIA");
    private final ProviderHttpClient http;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final SignalHistory signalHistory;
    private final String geckoKey;
    private final String coinalyzeKey;
    private final ScanWatchlist watchlist;
    private final NotificationTest notificationTest = new NotificationTest();
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private Instant coinalyzePausedUntil = Instant.EPOCH;
    private final ArrayDeque<ProviderUsage> recentCoinalyzeRequests = new ArrayDeque<>();
    private boolean refreshedCoverage;
    private Instant coreStartedAt = Instant.EPOCH;
    private Instant coreFinishedAt = Instant.EPOCH;
    private Instant auxiliaryAttemptedAt = Instant.EPOCH;

    private record ProviderUsage(Instant at, int cost) {}

    record Attempt(String status, Instant attemptedAt, Instant retryAt, String error) {}
    record Snapshot(Instant collectedAt, JsonNode data) {}
    record Feed(String id, String provider, Attempt attempt, Snapshot snapshot) {}
    record Overview(List<String> symbols, List<Feed> feeds, List<ProviderSignal> signals) {}
    record Market(String symbol, String exchange, String asset, String quote) {}
    record ScanEntry(String symbol, boolean enabled, Market market, Instant lastCompleteWindow) {}
    record ScanView(long version, int limit, List<ScanEntry> entries) {}


    ProviderService(ProviderHttpClient http, ObjectMapper mapper, JdbcTemplate jdbc, Clock clock, SignalHistory signalHistory,
            @Value("${market.providers.coingecko-key:}") String geckoKey,
            @Value("${market.providers.coinalyze-key:}") String coinalyzeKey,
            @Value("${market.providers.coinalyze-symbols:BTCUSDT_PERP.A,ETHUSDT_PERP.A,SOLUSDT_PERP.A,XRPUSDT_PERP.A,BNBUSDT_PERP.A,DOGEUSDT_PERP.A,ADAUSDT_PERP.A,BTWUSDT_PERP.A}") String symbols) {
        this.http = http;
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.clock = clock;
        this.signalHistory = signalHistory;
        this.geckoKey = geckoKey.strip();
        this.coinalyzeKey = coinalyzeKey.strip();
        this.watchlist = new ScanWatchlist(jdbc, mapper,
                Arrays.stream(symbols.split(",")).map(String::strip).distinct().toList());
    }

    @Scheduled(initialDelay = 20000, fixedDelay = 300000)
    void collectCoins() {
        if (geckoKey.isEmpty()) return;
        update(COINS, () -> {
            var url = GECKO.newBuilder().addQueryParameter("vs_currency", "usd")
                    .addQueryParameter("ids", "bitcoin,ethereum").build();
            var result = mapper.createArrayNode();
            for (JsonNode row : http.get(url, "x-cg-demo-api-key", geckoKey)) {
                if (!Set.of("bitcoin", "ethereum").contains(row.path("id").asText())) continue;
                var item = pick(row, List.of("id", "symbol", "last_updated"));
                putDecimals(item, row, List.of("current_price", "market_cap", "total_volume",
                        "circulating_supply", "price_change_percentage_24h"));
                result.add(item);
            }
            return result;
        });
    }

    @Scheduled(initialDelay = 30000, fixedRate = 300000)
    synchronized void collectFutures() {
        if (coinalyzeKey.isEmpty()) return;
        coreStartedAt = clock.instant();
        var symbols = watchlist.read().enabledSymbols();
        long window = ProviderSignal.latestClosedWindow(coreStartedAt);
        try {
            if (!coreStartedAt.isBefore(coinalyzePausedUntil)) {
                Snapshot coverage = refreshCoverage();
                if (coverage != null && !symbols.isEmpty()) {
                    collectHistory(coverage, symbols, List.of(CANDLES, OPEN_INTEREST), window);
                }
            }
            var signals = evaluateWindows(symbols, window, window);
            var evaluatedAt = clock.instant();
            signalHistory.record(signals, evaluatedAt);
            if (window == ProviderSignal.latestClosedWindow(evaluatedAt)) notificationTest.evaluate(signals, evaluatedAt, signalHistory);
        } finally {
            coreFinishedAt = clock.instant();
        }
    }

    @Scheduled(initialDelay = 150000, fixedRate = 300000)
    synchronized void collectAuxiliaryFutures() {
        Instant now = clock.instant();
        if (coinalyzeKey.isEmpty() || now.isBefore(coinalyzePausedUntil)
                || now.isBefore(coreFinishedAt.plusSeconds(60)) || now.isAfter(coreStartedAt.plusSeconds(180))
                || !auxiliaryAttemptedAt.isBefore(coreStartedAt)) return;
        Snapshot coverage = load(COVERAGE);
        if (coverage == null) return;
        var symbols = watchlist.read().enabledSymbols();
        if (symbols.isEmpty()) return;
        auxiliaryAttemptedAt = now;
        collectHistory(coverage, symbols, HISTORY.subList(2, HISTORY.size()),
                ProviderSignal.latestClosedWindow(now));
    }

    private Snapshot refreshCoverage() {
        Snapshot coverage = load(COVERAGE);
        if (!refreshedCoverage || coverage == null
                || coverage.collectedAt().isBefore(clock.instant().minus(1, ChronoUnit.DAYS))) {
            update(COVERAGE, () -> {
                var selected = mapper.createArrayNode();
                for (var row : coinalyze(COINALYZE.newBuilder().addPathSegment(COVERAGE).build())) {
                    if (row.path("is_perpetual").asBoolean() && !row.path("symbol").asText().isBlank()) {
                        selected.add(pick(row, List.of("symbol", "exchange", "symbol_on_exchange", "base_asset",
                                "quote_asset", "oi_lq_vol_denominated_in", "has_ohlcv_data", "has_long_short_ratio_data")));
                    }
                }
                return selected;
            });
            coverage = load(COVERAGE);
            refreshedCoverage = attempts.containsKey(COVERAGE) && "OK".equals(attempts.get(COVERAGE).status());
        }
        return coverage;
    }

    private void collectHistory(Snapshot coverage, List<String> symbols, List<String> feeds, long window) {
        for (String feed : feeds) {
            if (clock.instant().isBefore(coinalyzePausedUntil)) break;
            var eligible = eligibleSymbols(coverage.data(), symbols, feed);
            if (eligible.isEmpty()) {
                attempts.put(feed, new Attempt("UNSUPPORTED", clock.instant(), null, "选定标的没有可用的该类数据"));
                continue;
            }
            update(feed, () -> history(feed, eligible, window));
        }
    }

    private List<String> eligibleSymbols(JsonNode coverage, List<String> symbols, String feed) {
        var eligible = symbols.stream().filter(symbol -> {
            for (var market : coverage) {
                if (!market.path("symbol").asText().equals(symbol)) continue;
                return switch (feed) {
                    case "ohlcv-history" -> market.path("has_ohlcv_data").asBoolean();
                    case "long-short-ratio-history" -> market.path("has_long_short_ratio_data").asBoolean();
                    default -> true;
                };
            }
            return false;
        });
        return (feed.equals(CANDLES) || feed.equals(OPEN_INTEREST)
                ? eligible : eligible.limit(MAX_AUXILIARY_SYMBOLS)).toList();
    }

    private JsonNode history(String feed, List<String> eligible, long end) {
        long start = end - 287 * 300;
        var url = COINALYZE.newBuilder().addPathSegment(feed)
                .addQueryParameter("symbols", String.join(",", eligible)).addQueryParameter("interval", "5min")
                .addQueryParameter("from", Long.toString(start)).addQueryParameter("to", Long.toString(end));
        if (feed.equals("open-interest-history") || feed.equals("liquidation-history")) {
            url.addQueryParameter("convert_to_usd", "true");
        }
        var result = mapper.createArrayNode();
        var fields = switch (feed) {
            case "ohlcv-history" -> List.of("o", "h", "l", "c", "v", "bv");
            case "open-interest-history", "funding-rate-history" -> List.of("o", "h", "l", "c");
            case "long-short-ratio-history" -> List.of("r", "l", "s");
            case "liquidation-history" -> List.of("l", "s");
            default -> throw new IllegalArgumentException();
        };
        for (var series : coinalyze(url.build())) {
            String symbol = series.path("symbol").asText();
            if (!eligible.contains(symbol) || !series.path("history").isArray()) continue;
            var points = new java.util.TreeMap<Long, JsonNode>();
            for (var point : series.path("history")) {
                long time = point.path("t").asLong(-1);
                if (time < start || time > end || time % 300 != 0) continue;
                var item = mapper.createObjectNode().put("t", time);
                putDecimals(item, point, fields);
                if (fields.stream().filter(field -> !field.equals("bv")).allMatch(item::hasNonNull)) points.put(time, item);
            }
            ArrayNode samples = mapper.createArrayNode();
            points.values().forEach(samples::add);
            result.add(mapper.createObjectNode().put("symbol", symbol)
                    .put("missingPoints", 288 - samples.size()).set("history", samples));
        }
        return result;
    }

    private JsonNode coinalyze(HttpUrl url) {
        Instant now = clock.instant();
        Instant cutoff = now.minusSeconds(60);
        while (!recentCoinalyzeRequests.isEmpty() && !recentCoinalyzeRequests.getFirst().at().isAfter(cutoff)) {
            recentCoinalyzeRequests.removeFirst();
        }
        String symbols = url.queryParameter("symbols");
        int cost = symbols == null ? 1 : symbols.split(",").length;
        int used = recentCoinalyzeRequests.stream().mapToInt(ProviderUsage::cost).sum();
        if (used + cost > COINALYZE_CALLS_PER_MINUTE) {
            throw new ProviderHttpClient.Failure("达到 Coinalyze 本机请求额度，等待下一轮", 60);
        }
        recentCoinalyzeRequests.addLast(new ProviderUsage(now, cost));
        return http.get(url, "api_key", coinalyzeKey);
    }

    private com.fasterxml.jackson.databind.node.ObjectNode pick(JsonNode row, List<String> keys) {
        var item = mapper.createObjectNode();
        for (String key : keys) {
            var value = row.path(key);
            if (value.isBoolean() || value.isTextual() && value.textValue().length() <= 100) item.set(key, value);
        }
        return item;
    }

    private void putDecimals(com.fasterxml.jackson.databind.node.ObjectNode item, JsonNode row, List<String> fields) {
        for (String field : fields) {
            var value = row.path(field);
            if (!value.isNumber()) continue;
            var decimal = value.decimalValue();
            if (decimal.precision() <= 40 && Math.abs((long) decimal.scale()) <= 40) {
                item.put(field, decimal.toPlainString());
            }
        }
    }

    private void update(String feed, Supplier<JsonNode> fetch) {
        Instant now = clock.instant();
        Attempt previous = attempts.get(feed);
        if (previous != null && previous.retryAt() != null && now.isBefore(previous.retryAt())) return;
        try {
            JsonNode data = fetch.get();
            if (data.isEmpty()) throw new ProviderHttpClient.Failure("供应商未返回匹配数据", 0);
            jdbc.update("""
                    INSERT INTO market_provider_snapshot (feed, collected_at, payload) VALUES (?, ?, ?)
                    ON DUPLICATE KEY UPDATE collected_at = ?, payload = ?
                    """, feed, Timestamp.from(now), data.toString(), Timestamp.from(now), data.toString());
            attempts.put(feed, new Attempt("OK", now, null, null));
        } catch (ProviderHttpClient.Failure error) {
            Instant retryAt = now.plusSeconds(Math.max(feed.equals(COINS) ? 300 : 60, error.retrySeconds));
            if (!feed.equals(COINS) && error.retrySeconds > 0) coinalyzePausedUntil = retryAt;
            attempts.put(feed, new Attempt("ERROR", now, retryAt, error.getMessage()));
        } catch (RuntimeException error) {
            attempts.put(feed, new Attempt("ERROR", now, now.plusSeconds(300), "数据处理或快照写入失败"));
        }
    }

    private Snapshot load(String feed) {
        return jdbc.query("SELECT collected_at, payload FROM market_provider_snapshot WHERE feed = ?", (rs, row) ->
                new Snapshot(rs.getTimestamp("collected_at").toInstant(), parse(rs.getString("payload"))), feed)
                .stream().findFirst().orElse(null);
    }

    private JsonNode parse(String payload) {
        try {
            return mapper.readTree(payload);
        } catch (java.io.IOException invalid) {
            throw new IllegalStateException("数据源快照格式异常");
        }
    }

    private List<ProviderSignal> evaluateWindows(List<String> symbols, long start, long end) {
        Snapshot candles = load(CANDLES);
        Snapshot oi = load(OPEN_INTEREST);
        return ProviderSignal.evaluateWindows(symbols, candles == null ? null : candles.data(),
                oi == null ? null : oi.data(), start, end);
    }

    NotificationTest.View notificationTest() {
        return new NotificationTest.View(watchlist.read().enabledSymbols(), notificationTest.read(clock.instant()));
    }

    NotificationTest.Preview previewNotificationTest(NotificationTest.Thresholds thresholds) {
        thresholds.validate(watchlist.read().enabledSymbols());
        long end = ProviderSignal.latestClosedWindow(clock.instant());
        var signals = evaluateWindows(List.of(thresholds.symbol()), end - 287L * ProviderSignal.BAR_SECONDS, end);
        return new NotificationTest.Preview(thresholds, signals.stream().filter(signal -> !signal.outcome().equals("UNKNOWN")).count(),
                signals.stream().filter(thresholds::matches).count());
    }

    NotificationTest.Status armNotificationTest(NotificationTest.Thresholds thresholds) {
        var preview = previewNotificationTest(thresholds);
        if (preview.matches() == 0) {
            throw new IntegrationException(409, "当前快照下测试阈值没有额外命中，请调整后预览");
        }
        return notificationTest.arm(thresholds, clock.instant(), signalHistory.notificationTestConfigVersion());
    }

    NotificationTest.View cancelNotificationTest() {
        notificationTest.cancel(clock.instant());
        return notificationTest();
    }

    List<ProviderSignal> replay() {
        Snapshot candles = load(CANDLES);
        Snapshot oi = load(OPEN_INTEREST);
        if (candles == null || oi == null) return List.of();
        long end = ProviderSignal.latestClosedWindow(clock.instant());
        return ProviderSignal.evaluateWindows(watchlist.read().enabledSymbols(), candles.data(), oi.data(),
                end - 287L * ProviderSignal.BAR_SECONDS, end);
    }

    Overview overview(boolean summary) {
        var symbols = watchlist.read().enabledSymbols();
        Map<String, String> feeds = new LinkedHashMap<>();
        feeds.put(COINS, "CoinGecko");
        feeds.put(COVERAGE, "Coinalyze");
        HISTORY.forEach(key -> feeds.put(key, "Coinalyze"));
        List<Feed> results = feeds.entrySet().stream().map(entry -> {
            boolean configured = !(entry.getKey().equals(COINS) ? geckoKey : coinalyzeKey).isEmpty();
            Attempt attempt = attempts.getOrDefault(entry.getKey(),
                    new Attempt(configured ? "WAITING" : "NOT_CONFIGURED", null, null, null));
            return new Feed(entry.getKey(), entry.getValue(), attempt, load(entry.getKey()));
        }).toList();
        List<ProviderSignal> signals = ProviderSignal.evaluate(symbols, results, clock.instant());
        results = results.stream().map(feed -> {
            if (feed.snapshot() == null || feed.id().equals(COINS)) return feed;
            if (summary) return new Feed(feed.id(), feed.provider(), feed.attempt(),
                    new Snapshot(feed.snapshot().collectedAt(), null));
            if (!feed.id().equals(COVERAGE)) return feed;
            var visible = mapper.createArrayNode();
            feed.snapshot().data().forEach(row -> {
                if (WATCHED_ASSETS.contains(row.path("base_asset").asText())
                        || symbols.contains(row.path("symbol").asText())) visible.add(row);
            });
            return new Feed(feed.id(), feed.provider(), feed.attempt(),
                    new Snapshot(feed.snapshot().collectedAt(), visible));
        }).toList();
        return new Overview(symbols, results, signals);
    }

    ScanView scanView() {
        return scanView(watchlist.read(), load(COVERAGE));
    }

    ScanView saveScan(ScanWatchlist.Config update) {
        Snapshot coverage = load(COVERAGE);
        var symbols = new HashSet<String>();
        if (coverage != null) coverage.data().forEach(row -> {
            if (scannable(row)) symbols.add(row.path("symbol").asText());
        });
        return scanView(watchlist.save(update, symbols), coverage);
    }

    List<Market> searchMarkets(String query) {
        String term = query.strip().toUpperCase(Locale.ROOT);
        if (term.length() > 80) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "搜索词过长");
        Snapshot coverage = load(COVERAGE);
        if (term.isEmpty() || coverage == null) return List.of();
        var results = new java.util.ArrayList<Market>();
        coverage.data().forEach(row -> {
            if (!scannable(row)) return;
            Market market = market(row);
            if (market.asset().toUpperCase(Locale.ROOT).contains(term)
                    || market.symbol().toUpperCase(Locale.ROOT).contains(term)) results.add(market);
        });
        return results.stream().sorted(Comparator
                .comparing((Market item) -> !item.asset().equalsIgnoreCase(term))
                .thenComparing(item -> !item.symbol().endsWith(".A"))
                .thenComparing(Market::symbol)).limit(25).toList();
    }

    private ScanView scanView(ScanWatchlist.Config config, Snapshot coverage) {
        Map<String, Market> markets = new HashMap<>();
        if (coverage != null) coverage.data().forEach(row -> {
            Market market = market(row);
            markets.put(market.symbol(), market);
        });
        Map<String, Instant> latest = new HashMap<>();
        if (!config.entries().isEmpty()) {
            var symbols = config.entries().stream().map(ScanWatchlist.Entry::symbol).toList();
            String placeholders = String.join(",", java.util.Collections.nCopies(symbols.size(), "?"));
            jdbc.query("""
                    SELECT symbol, MAX(window_epoch) FROM market_signal_history
                    WHERE outcome IN ('MATCH', 'NO_MATCH') AND symbol IN (%s) GROUP BY symbol
                    """.formatted(placeholders), row -> {
                latest.put(row.getString(1), Instant.ofEpochSecond(row.getLong(2)));
            }, symbols.toArray());
        }
        var entries = config.entries().stream().map(entry -> new ScanEntry(entry.symbol(), entry.enabled(),
                markets.get(entry.symbol()), latest.get(entry.symbol()))).toList();
        return new ScanView(config.version(), ScanWatchlist.MAX_ENABLED, entries);
    }

    private static boolean scannable(JsonNode row) {
        return row.path("has_ohlcv_data").asBoolean() && "USDT".equals(row.path("quote_asset").asText());
    }

    private static Market market(JsonNode row) {
        return new Market(row.path("symbol").asText(), row.path("exchange").asText(),
                row.path("base_asset").asText(), row.path("quote_asset").asText());
    }

}
