package com.ai2b.crypto.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.ai2b.crypto.integration.IntegrationClients;
import com.ai2b.crypto.integration.IntegrationException;
import com.ai2b.crypto.integration.IntegrationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SignalTelegramWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-05T08:00:30Z");
    private static final String SYMBOL = "BTCUSDT_PERP.A";
    private static final String TOKEN = "123456789:abcdefghijklmnopqrstuvw";
    @Autowired SignalHistory history;
    @Autowired ProviderService providers;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired IntegrationService integrations;
    @MockitoBean IntegrationClients clients;

    @Test
    void duplicatedWindowAndRestartSendOnlyOnceAndExposeReceipt() {
        configure(true, "P1");
        record("MATCH", NOW);
        record("MATCH", NOW.plusSeconds(5));
        assertThat(count()).isEqualTo(1);
        when(clients.telegramSend(any(), eq("-123"), contains("OI 变化 6%"))).thenReturn("telegram:42");
        worker(NOW.plusSeconds(10)).runOnce();
        worker(NOW.plusSeconds(20)).runOnce();
        verify(clients, times(1)).telegramSend(any(), eq("-123"), contains("OI 变化 6%"));
        var delivery = history.page(SYMBOL, "MATCH", NOW.minusSeconds(360), NOW, 1, 30).items()
                .getFirst().delivery();
        assertThat(delivery.status()).isEqualTo("SENT");
        assertThat(delivery.messageId()).isEqualTo("telegram:42");
        assertThat(delivery.attempts()).isEqualTo(1);
    }

    @Test
    void onlyNewFreshMatchMayQueueAndReplayDoesNotWrite() {
        record("MATCH", NOW);
        configure(true, "P1");
        record("MATCH", NOW.plusSeconds(10));
        var later = NOW.plusSeconds(300);
        record("NO_MATCH", later);
        history.record(List.of(signal("ETHUSDT_PERP.A", "MATCH", NOW)), later);
        assertThat(providers.replay()).isEmpty();
        configure(true, "P0");
        record("MATCH", later.plusSeconds(300));
        assertThat(count()).isZero();
        verify(clients, never()).telegramSend(any(), anyString(), anyString());
    }

    @Test
    void retriesDefiniteThrottleButStopsWhenDeliveryIsAmbiguous() {
        configure(true, "P1");
        record("MATCH", NOW);
        when(clients.telegramSend(any(), anyString(), anyString()))
                .thenThrow(new IntegrationException(429, "Rate limited", false, 10))
                .thenThrow(new IntegrationException(502, "Network timeout", false, 0));
        worker(NOW).runOnce();
        worker(NOW.plusSeconds(9)).runOnce();
        verify(clients, times(1)).telegramSend(any(), anyString(), anyString());
        worker(NOW.plusSeconds(10)).runOnce();
        worker(NOW.plusSeconds(70)).runOnce();
        verify(clients, times(2)).telegramSend(any(), anyString(), anyString());
        assertThat(status()).isEqualTo("UNKNOWN");
    }

    @Test
    void invalidatesPendingSettingsAndNeverReclaimsExpiredSend() {
        configure(true, "P1");
        record("MATCH", NOW);
        configure(false, "P1");
        worker(NOW).runOnce();
        assertThat(status()).isEqualTo("CANCELLED");
        jdbc.update("UPDATE signal_telegram_outbox SET status='SENDING', lease_until_epoch=?", NOW.getEpochSecond());
        worker(NOW.plusSeconds(1)).runOnce();
        assertThat(status()).isEqualTo("UNKNOWN");
        verify(clients, never()).telegramSend(any(), anyString(), anyString());
    }

    @Test
    void temporaryThresholdQueuesOnlyOneNewWindowThroughTheRealOutbox() {
        configure(true, "P1");
        var test = new NotificationTest();
        var thresholds = testThresholds();
        test.arm(thresholds, NOW, history.notificationTestConfigVersion());
        test.evaluate(List.of(testCandidate(NOW)), NOW, history);
        assertThat(count()).isZero();

        Instant next = NOW.plusSeconds(300);
        var signal = testCandidate(next);
        history.record(List.of(signal), next);
        test.evaluate(List.of(signal), next, history);
        test.evaluate(List.of(testCandidate(next.plusSeconds(300))), next.plusSeconds(300), history);
        assertThat(test.read(next).state()).isEqualTo("QUEUED");
        assertThat(count()).isEqualTo(1);
        when(clients.telegramSend(any(), eq("-123"), contains("Telegram 通知测试"))).thenReturn("telegram:55");
        worker(next).runOnce();
        verify(clients, times(1)).telegramSend(any(), eq("-123"), contains("Telegram 通知测试"));
        var delivery = history.page(SYMBOL, "MATCH", next.minusSeconds(600), next, 1, 30).items().getFirst();
        assertThat(delivery.signal().ruleVersion()).isEqualTo(NotificationTest.RULE_VERSION);
        assertThat(delivery.delivery().messageId()).isEqualTo("telegram:55");
        assertThat(history.page(SYMBOL, "NO_MATCH", next.minusSeconds(600), next, 1, 30).total()).isEqualTo(1);
    }

    @Test
    void temporaryThresholdExpiresAndNeverUsesChangedTelegramSettings() {
        configure(true, "P1");
        var test = new NotificationTest();
        test.arm(testThresholds(), NOW, history.notificationTestConfigVersion());
        Instant expiry = NOW.plusSeconds(1800);
        test.evaluate(List.of(testCandidate(expiry)), expiry, history);
        assertThat(test.read(expiry).state()).isEqualTo("EXPIRED");

        test.arm(testThresholds(), expiry, history.notificationTestConfigVersion());
        configure(true, "P1");
        Instant next = expiry.plusSeconds(300);
        test.evaluate(List.of(testCandidate(next)), next, history);
        assertThat(test.read(next).state()).isEqualTo("SKIPPED");
        assertThat(count()).isZero();
    }

    private NotificationTest.Thresholds testThresholds() {
        return new NotificationTest.Thresholds(SYMBOL, new java.math.BigDecimal("0.5"), new java.math.BigDecimal("0.1"));
    }

    private ProviderSignal testCandidate(Instant now) {
        return new ProviderSignal(SYMBOL, "NO_MATCH", Instant.ofEpochSecond(ProviderSignal.latestClosedWindow(now)),
                "0.6", "0.002", ProviderSignal.RULE_VERSION, "COMPLETE",
                new ProviderSignal.Evidence("6", java.util.Collections.nCopies(12, "10"), "1000", "1002"));
    }

    private void configure(boolean enabled, String severity) {
        integrations.save("TELEGRAM", new IntegrationService.Update(integrations.config("TELEGRAM").version(),
                enabled, Map.of("chatId", "-123", "minimumSeverity", severity, "includeEvidence", true), TOKEN, false));
    }

    private void record(String outcome, Instant now) {
        history.record(List.of(signal(SYMBOL, outcome, now)), now);
    }

    private ProviderSignal signal(String symbol, String outcome, Instant now) {
        return new ProviderSignal(symbol, outcome, Instant.ofEpochSecond(ProviderSignal.latestClosedWindow(now)),
                "2.5", "0.06", 1, "COMPLETE", null);
    }

    private SignalTelegramWorker worker(Instant now) {
        return new SignalTelegramWorker(jdbc, transactions, integrations, clients,
                Clock.fixed(now, ZoneOffset.UTC), true);
    }

    private long count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM signal_telegram_outbox", Long.class);
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM signal_telegram_outbox", String.class);
    }
}
