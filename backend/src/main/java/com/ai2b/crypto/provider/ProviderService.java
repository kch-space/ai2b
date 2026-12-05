package com.ai2b.crypto.provider;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import okhttp3.HttpUrl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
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
    // Two signal feeds plus three auxiliary feeds consume at most 37 calls per round.
    private static final int MAX_SYMBOLS = 8;
    private static final int MAX_AUXILIARY_SYMBOLS = 7;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.-]{1,80}");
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
    private final List<String> symbols;
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private Instant coinalyzePausedUntil = Instant.EPOCH;
    private boolean refreshedCoverage;

    record Attempt(String status, Instant attemptedAt, Instant retryAt, String error) {}
    record Snapshot(Instant collectedAt, JsonNode data) {}
    record Feed(String id, String provider, Attempt attempt, Snapshot snapshot) {}
    record Overview(List<String> symbols, List<Feed> feeds, List<ProviderSignal> signals) {}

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
        this.symbols = Arrays.stream(symbols.split(",")).map(String::strip).distinct().toList();
        if (this.symbols.isEmpty() || this.symbols.size() > MAX_SYMBOLS || this.symbols.stream().anyMatch(s -> !ID.matcher(s).matches())) {
            throw new IllegalArgumentException("Coinalyze 需要 1 至 " + MAX_SYMBOLS + " 个有效的供应商标的 ID");
        }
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
    void collectFutures() {
        if (coinalyzeKey.isEmpty()) return;
        long window = ProviderSignal.latestClosedWindow(clock.instant());
        if (!clock.instant().isBefore(coinalyzePausedUntil)) refreshFutures(window);
        signalHistory.record(evaluateWindows(window, window), clock.instant());
    }

    private void refreshFutures(long window) {
        Snapshot coverage = load(COVERAGE);
        if (coverage == null || coverage.collectedAt().isBefore(clock.instant().minus(1, ChronoUnit.DAYS))
                || (!refreshedCoverage && !coverageIncludesConfiguredSymbols(coverage.data()))) {
            update(COVERAGE, () -> {
                var selected = mapper.createArrayNode();
                for (var row : coinalyze(COINALYZE.newBuilder().addPathSegment(COVERAGE).build())) {
                    if (row.path("is_perpetual").asBoolean() && (WATCHED_ASSETS.contains(row.path("base_asset").asText())
                            || symbols.contains(row.path("symbol").asText()))) {
                        selected.add(pick(row, List.of("symbol", "exchange", "symbol_on_exchange", "base_asset",
                                "quote_asset", "oi_lq_vol_denominated_in", "has_ohlcv_data", "has_long_short_ratio_data")));
                    }
                }
                return selected;
            });
            coverage = load(COVERAGE);
            refreshedCoverage = attempts.containsKey(COVERAGE) && "OK".equals(attempts.get(COVERAGE).status());
        }
        if (coverage == null) return;
        for (String feed : HISTORY) {
            if (clock.instant().isBefore(coinalyzePausedUntil)) break;
            var eligible = eligibleSymbols(coverage.data(), feed);
            if (eligible.isEmpty()) {
                attempts.put(feed, new Attempt("UNSUPPORTED", clock.instant(), null, "选定标的没有可用的该类数据"));
                continue;
            }
            update(feed, () -> history(feed, eligible, window));
        }
    }

    private boolean coverageIncludesConfiguredSymbols(JsonNode coverage) {
        var available = new java.util.HashSet<String>();
        coverage.forEach(market -> available.add(market.path("symbol").asText()));
        return available.containsAll(symbols);
    }

    private List<String> eligibleSymbols(JsonNode coverage, String feed) {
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

    List<ProviderSignal> evaluateWindows(long start, long end) {
        Snapshot candles = load(CANDLES);
        Snapshot oi = load(OPEN_INTEREST);
        return ProviderSignal.evaluateWindows(symbols, candles == null ? null : candles.data(),
                oi == null ? null : oi.data(), start, end);
    }

    List<ProviderSignal> replay() {
        Snapshot candles = load(CANDLES);
        Snapshot oi = load(OPEN_INTEREST);
        if (candles == null || oi == null) return List.of();
        long end = ProviderSignal.latestClosedWindow(clock.instant());
        return ProviderSignal.evaluateWindows(symbols, candles.data(), oi.data(),
                end - 287L * ProviderSignal.BAR_SECONDS, end);
    }

    Overview overview(boolean summary) {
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
        if (summary) {
            results = results.stream().map(feed -> feed.id().equals(COINS) || feed.snapshot() == null
                    ? feed : new Feed(feed.id(), feed.provider(), feed.attempt(),
                            new Snapshot(feed.snapshot().collectedAt(), null))).toList();
        }
        return new Overview(symbols, results, signals);
    }
}
