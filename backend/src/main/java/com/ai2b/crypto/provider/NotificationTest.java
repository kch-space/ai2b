package com.ai2b.crypto.provider;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.ai2b.crypto.integration.IntegrationException;

final class NotificationTest {
    static final int RULE_VERSION = 0;
    private static final long DURATION_SECONDS = 1800;
    private static final BigDecimal MIN_VOLUME = new BigDecimal("0.1");
    private static final BigDecimal MAX_VOLUME = new BigDecimal("2");
    private static final BigDecimal MIN_OI = new BigDecimal("0.01");
    private static final BigDecimal MAX_OI = new BigDecimal("5");

    record Thresholds(String symbol, BigDecimal volume, BigDecimal oiPercent) {
        void validate(List<String> enabledSymbols) {
            if (symbol == null || !enabledSymbols.contains(symbol) || !inRange(volume, MIN_VOLUME, MAX_VOLUME)
                    || !inRange(oiPercent, MIN_OI, MAX_OI)) {
                throw new IntegrationException(400, "请选择启用的合约，成交量倍数须在 0.1–2，OI 变化须在 0.01%–5%");
            }
        }

        boolean matches(ProviderSignal signal) {
            if (!symbol.equals(signal.symbol()) || !"NO_MATCH".equals(signal.outcome())) return false;
            var evidence = signal.evidence();
            var baseline = evidence.baselineVolumes().stream().map(BigDecimal::new)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            var scaledVolume = new BigDecimal(evidence.volume()).multiply(BigDecimal.valueOf(evidence.baselineVolumes().size()));
            var previousOi = new BigDecimal(evidence.previousOiUsd());
            var change = new BigDecimal(evidence.latestOiUsd()).subtract(previousOi).abs().movePointRight(2);
            return scaledVolume.compareTo(baseline.multiply(volume)) >= 0
                    && change.compareTo(previousOi.multiply(oiPercent)) >= 0;
        }

        private static boolean inRange(BigDecimal value, BigDecimal minimum, BigDecimal maximum) {
            return value != null && value.scale() <= 4 && value.compareTo(minimum) >= 0 && value.compareTo(maximum) <= 0;
        }
    }

    record Status(String state, Thresholds thresholds, Instant expiresAt, Instant matchedWindow) {}
    record View(List<String> symbols, Status test) {}
    record Preview(Thresholds thresholds, long evaluated, long matches) {}

    private Status status;
    private Instant armedAt;
    private long configVersion;

    synchronized Status read(Instant now) {
        if (status != null && "ARMED".equals(status.state()) && !now.isBefore(status.expiresAt())) {
            transition("EXPIRED", null);
        }
        return status;
    }

    synchronized Status arm(Thresholds thresholds, Instant now, long version) {
        if (active(now)) throw new IntegrationException(409, "已有通知测试正在等待命中");
        armedAt = now;
        configVersion = version;
        status = new Status("ARMED", thresholds, now.plusSeconds(DURATION_SECONDS), null);
        return status;
    }

    synchronized Status cancel(Instant now) {
        if (active(now)) transition("CANCELLED", null);
        return status;
    }

    synchronized void evaluate(List<ProviderSignal> signals, Instant now, SignalHistory history) {
        if (!active(now)) return;
        for (var signal : signals) {
            if (!signal.windowStart().plusSeconds(ProviderSignal.BAR_SECONDS).isAfter(armedAt)
                    || !status.thresholds().matches(signal)) continue;
            var test = new ProviderSignal(signal.symbol(), "MATCH", signal.windowStart(), signal.relativeVolume(),
                    signal.oiChangeRatio(), RULE_VERSION, "NOTIFICATION_TEST", signal.evidence());
            boolean queued = history.recordNotificationTest(test, now, configVersion);
            transition(queued ? "QUEUED" : "SKIPPED", signal.windowStart());
            return;
        }
    }

    private boolean active(Instant now) {
        var current = read(now);
        return current != null && "ARMED".equals(current.state());
    }

    private void transition(String state, Instant window) {
        status = new Status(state, status.thresholds(), status.expiresAt(), window);
    }
}
