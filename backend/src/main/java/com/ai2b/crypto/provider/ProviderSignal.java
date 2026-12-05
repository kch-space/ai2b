package com.ai2b.crypto.provider;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/** Observational rule using closed, aligned Coinalyze five-minute samples for one market. */
record ProviderSignal(String symbol, String outcome, Instant windowStart, String relativeVolume, String oiChangeRatio,
        int ruleVersion, String reason, Evidence evidence) {
    static final int BAR_SECONDS = 300;
    static final int RULE_VERSION = 1;
    private static final int BASELINE_BARS = 12;
    private static final BigDecimal VOLUME_THRESHOLD = new BigDecimal("2");
    private static final BigDecimal OI_THRESHOLD = new BigDecimal("0.05");

    record Evidence(String volume, List<String> baselineVolumes, String previousOiUsd, String latestOiUsd) {}

    static long latestClosedWindow(Instant now) {
        return now.getEpochSecond() / BAR_SECONDS * BAR_SECONDS - BAR_SECONDS;
    }

    static List<ProviderSignal> evaluate(List<String> symbols, List<ProviderService.Feed> feeds, Instant now) {
        return evaluateWindows(symbols, data(feeds, ProviderService.CANDLES), data(feeds, ProviderService.OPEN_INTEREST),
                latestClosedWindow(now), latestClosedWindow(now));
    }

    static List<ProviderSignal> evaluateWindows(List<String> symbols, JsonNode candles, JsonNode openInterest,
            long start, long end) {
        var results = new java.util.ArrayList<ProviderSignal>();
        for (String symbol : symbols) {
            var volumeByTime = values(candles, symbol, "v");
            var oiByTime = values(openInterest, symbol, "c");
            for (long target = start; target <= end; target += BAR_SECONDS) {
                results.add(evaluate(symbol, volumeByTime, oiByTime, target));
            }
        }
        return results;
    }

    private static ProviderSignal evaluate(String symbol, Map<Long, BigDecimal> candles,
            Map<Long, BigDecimal> oi, long target) {
        var baseline = new java.util.ArrayList<String>(BASELINE_BARS);
        BigDecimal total = BigDecimal.ZERO;
        for (int offset = BASELINE_BARS; offset > 0; offset--) {
            var volume = candles.get(target - (long) offset * BAR_SECONDS);
            if (volume == null) return unknown(symbol, target, "MISSING_VOLUME_BASELINE");
            baseline.add(volume.toPlainString());
            total = total.add(volume);
        }
        var volume = candles.get(target);
        var previousOi = oi.get(target - BAR_SECONDS);
        var latestOi = oi.get(target);
        if (volume == null || previousOi == null || latestOi == null) {
            return unknown(symbol, target, "MISSING_ALIGNED_SAMPLE");
        }
        var evidence = new Evidence(volume.toPlainString(), baseline, previousOi.toPlainString(), latestOi.toPlainString());
        if (total.signum() <= 0 || previousOi.signum() <= 0) {
            return new ProviderSignal(symbol, "UNKNOWN", Instant.ofEpochSecond(target), null, null, RULE_VERSION,
                    "INVALID_BASELINE", evidence);
        }
        var scaledVolume = volume.multiply(BigDecimal.valueOf(BASELINE_BARS));
        var oiDelta = latestOi.subtract(previousOi);
        var volumeRatio = scaledVolume.divide(total, MathContext.DECIMAL64);
        var oiChange = oiDelta.divide(previousOi, MathContext.DECIMAL64);
        boolean matched = scaledVolume.compareTo(total.multiply(VOLUME_THRESHOLD)) >= 0
                && oiDelta.abs().compareTo(previousOi.multiply(OI_THRESHOLD)) >= 0;
        return new ProviderSignal(symbol, matched ? "MATCH" : "NO_MATCH", Instant.ofEpochSecond(target),
                volumeRatio.toPlainString(), oiChange.toPlainString(), RULE_VERSION, "COMPLETE", evidence);
    }

    private static ProviderSignal unknown(String symbol, long target, String reason) {
        return new ProviderSignal(symbol, "UNKNOWN", Instant.ofEpochSecond(target), null, null, RULE_VERSION, reason, null);
    }

    private static JsonNode data(List<ProviderService.Feed> feeds, String id) {
        return feeds.stream().filter(feed -> feed.id().equals(id) && feed.snapshot() != null)
                .map(feed -> feed.snapshot().data()).findFirst().orElse(null);
    }

    private static Map<Long, BigDecimal> values(JsonNode data, String symbol, String field) {
        Map<Long, BigDecimal> result = new HashMap<>();
        if (data == null) return result;
        for (var market : data) {
            if (!market.path("symbol").asText().equals(symbol)) continue;
            for (var point : market.path("history")) {
                if (!point.path(field).isTextual()) continue;
                var value = new BigDecimal(point.path(field).textValue());
                if (value.signum() >= 0) result.put(point.path("t").asLong(), value);
            }
            break;
        }
        return result;
    }
}
