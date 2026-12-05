package com.ai2b.crypto.provider;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;

/** Observational rule using closed, aligned Coinalyze five-minute samples for one market. */
record ProviderSignal(String symbol, String outcome, Instant windowStart, String relativeVolume, String oiChangeRatio) {
    private static final int BAR_SECONDS = 300;
    private static final int BASELINE_BARS = 12;
    private static final BigDecimal VOLUME_THRESHOLD = new BigDecimal("2");
    private static final BigDecimal OI_THRESHOLD = new BigDecimal("0.05");

    static List<ProviderSignal> evaluate(List<String> symbols, List<ProviderService.Feed> feeds, Instant now) {
        JsonNode candles = data(feeds, "ohlcv-history");
        JsonNode openInterest = data(feeds, "open-interest-history");
        long target = now.getEpochSecond() / BAR_SECONDS * BAR_SECONDS - BAR_SECONDS;
        return symbols.stream().map(symbol -> evaluate(symbol, series(candles, symbol),
                series(openInterest, symbol), target)).toList();
    }

    private static ProviderSignal evaluate(String symbol, JsonNode candles, JsonNode oi, long target) {
        var unknown = new ProviderSignal(symbol, "UNKNOWN", Instant.ofEpochSecond(target), null, null);
        BigDecimal total = BigDecimal.ZERO;
        for (int offset = 1; offset <= BASELINE_BARS; offset++) {
            var volume = value(candles, target - (long) offset * BAR_SECONDS, "v");
            if (volume == null) return unknown;
            total = total.add(volume);
        }
        var latestVolume = value(candles, target, "v");
        var previousOi = value(oi, target - BAR_SECONDS, "c");
        var latestOi = value(oi, target, "c");
        if (latestVolume == null || previousOi == null || latestOi == null
                || total.signum() <= 0 || previousOi.signum() <= 0) return unknown;
        var volumeRatio = latestVolume.multiply(BigDecimal.valueOf(BASELINE_BARS)).divide(total, MathContext.DECIMAL64);
        var oiChange = latestOi.subtract(previousOi).divide(previousOi, MathContext.DECIMAL64);
        boolean matched = volumeRatio.compareTo(VOLUME_THRESHOLD) >= 0
                && oiChange.abs().compareTo(OI_THRESHOLD) >= 0;
        return new ProviderSignal(symbol, matched ? "MATCH" : "NO_MATCH", Instant.ofEpochSecond(target),
                volumeRatio.toPlainString(), oiChange.toPlainString());
    }

    private static BigDecimal value(JsonNode series, long time, String field) {
        for (var point : series) {
            if (point.path("t").asLong() != time || !point.path(field).isTextual()) continue;
            var value = new BigDecimal(point.path(field).textValue());
            return value.signum() < 0 ? null : value;
        }
        return null;
    }

    private static JsonNode data(List<ProviderService.Feed> feeds, String id) {
        return feeds.stream().filter(feed -> feed.id().equals(id) && feed.snapshot() != null)
                .map(feed -> feed.snapshot().data()).findFirst().orElse(MissingNode.getInstance());
    }

    private static JsonNode series(JsonNode data, String symbol) {
        for (var market : data) {
            if (market.path("symbol").asText().equals(symbol)) return market.path("history");
        }
        return MissingNode.getInstance();
    }
}
