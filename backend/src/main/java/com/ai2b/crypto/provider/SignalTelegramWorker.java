package com.ai2b.crypto.provider;

import java.time.Clock;
import java.util.UUID;

import com.ai2b.crypto.integration.IntegrationClients;
import com.ai2b.crypto.integration.IntegrationException;
import com.ai2b.crypto.integration.IntegrationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class SignalTelegramWorker {
    private static final int MAX_ATTEMPTS = 3;
    private static final int LEASE_SECONDS = 60;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final IntegrationService integrations;
    private final IntegrationClients clients;
    private final Clock clock;
    private final boolean workerEnabled;

    SignalTelegramWorker(JdbcTemplate jdbc, TransactionTemplate transactions, IntegrationService integrations,
            IntegrationClients clients, Clock clock, @Value("${integrations.telegram-worker-enabled:true}") boolean workerEnabled) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.integrations = integrations;
        this.clients = clients;
        this.clock = clock;
        this.workerEnabled = workerEnabled;
    }

    private record Job(String symbol, int ruleVersion, long window, long configVersion, String text, int attempts) {}
    private record Claim(Job job, String lease, IntegrationService.Config config) {}

    @Scheduled(initialDelay = 10000, fixedDelay = 5000)
    void poll() {
        if (workerEnabled) runOnce();
    }

    void runOnce() {
        Claim claim = transactions.execute(transaction -> claim(clock.instant().getEpochSecond()));
        if (claim == null) return;
        String messageId;
        try {
            String chat = IntegrationService.text(claim.config().settings(), "chatId");
            messageId = clients.telegramSend(claim.config(), chat, claim.job().text());
        } catch (IntegrationException failure) {
            if (failure.status == 429 && claim.job().attempts() < MAX_ATTEMPTS) {
                finish(claim, "PENDING", "RATE_LIMITED", null, Math.clamp(failure.retrySeconds, 1, 3600));
            } else if (failure.permanent || failure.status == 429) {
                finish(claim, "FAILED", failure.status == 429 ? "RETRY_LIMIT" : "REJECTED", null, 0);
            } else {
                finish(claim, "UNKNOWN", "DELIVERY_UNKNOWN", null, 0);
            }
            return;
        } catch (RuntimeException failure) {
            finish(claim, "UNKNOWN", "DELIVERY_UNKNOWN", null, 0);
            return;
        }
        finish(claim, "SENT", null, messageId, 0);
    }

    private Claim claim(long now) {
        var config = integrations.lockTelegramConfig();
        jdbc.update("""
                UPDATE signal_telegram_outbox SET status='UNKNOWN', detail='LEASE_EXPIRED', updated_epoch=?,
                    lease_token=NULL, lease_until_epoch=NULL
                WHERE status='SENDING' AND lease_until_epoch<=?
                """, now, now);
        // A Telegram 429 pauses the entire queue for this bot configuration.
        Integer paused = jdbc.queryForObject("""
                SELECT COUNT(*) FROM signal_telegram_outbox
                WHERE config_version=? AND status='PENDING' AND detail='RATE_LIMITED' AND next_attempt_epoch>?
                """, Integer.class, config.version(), now);
        if (paused != null && paused > 0) return null;
        var jobs = jdbc.query("""
                SELECT symbol, rule_version, window_epoch, config_version, message_text, attempts
                FROM signal_telegram_outbox WHERE status='PENDING' AND next_attempt_epoch<=?
                ORDER BY next_attempt_epoch, window_epoch, symbol, rule_version LIMIT 1 FOR UPDATE
                """, (row, index) -> new Job(row.getString(1), row.getInt(2), row.getLong(3), row.getLong(4),
                        row.getString(5), row.getInt(6) + 1), now);
        if (jobs.isEmpty()) return null;
        Job job = jobs.getFirst();
        if (!config.enabled() || config.version() != job.configVersion() || config.storedSecret() == null) {
            jdbc.update("""
                    UPDATE signal_telegram_outbox SET status='CANCELLED', detail='CONFIG_CHANGED', updated_epoch=?
                    WHERE symbol=? AND rule_version=? AND window_epoch=?
                    """, now, job.symbol(), job.ruleVersion(), job.window());
            return null;
        }
        String lease = UUID.randomUUID().toString();
        jdbc.update("""
                UPDATE signal_telegram_outbox SET status='SENDING', attempts=?, updated_epoch=?,
                    lease_token=?, lease_until_epoch=?, detail=NULL
                WHERE symbol=? AND rule_version=? AND window_epoch=?
                """, job.attempts(), now, lease, now + LEASE_SECONDS, job.symbol(), job.ruleVersion(), job.window());
        return new Claim(job, lease, config);
    }

    private void finish(Claim claim, String status, String detail, String id, long delay) {
        Job job = claim.job();
        long now = clock.instant().getEpochSecond();
        transactions.executeWithoutResult(transaction -> {
            var config = integrations.lockTelegramConfig();
            boolean supersededRetry = status.equals("PENDING") && config.version() != job.configVersion();
            jdbc.update("""
                    UPDATE signal_telegram_outbox SET status=?, detail=?, provider_message_id=?, updated_epoch=?,
                        next_attempt_epoch=?, lease_token=NULL, lease_until_epoch=NULL
                    WHERE symbol=? AND rule_version=? AND window_epoch=? AND status='SENDING' AND lease_token=?
                    """, supersededRetry ? "CANCELLED" : status, supersededRetry ? "CONFIG_CHANGED" : detail,
                    id, now, now + delay, job.symbol(), job.ruleVersion(), job.window(), claim.lease());
        });
    }
}
