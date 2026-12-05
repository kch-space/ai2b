package com.ai2b.crypto.provider;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import com.ai2b.crypto.integration.IntegrationException;
import org.springframework.http.ResponseEntity;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/signals")
class SignalController {
    private static final Set<String> OUTCOMES = Set.of("", "MATCH", "NO_MATCH", "UNKNOWN");
    private final SignalHistory history;
    private final ProviderService providers;
    private final Clock clock;

    SignalController(SignalHistory history, ProviderService providers, Clock clock) {
        this.history = history;
        this.providers = providers;
        this.clock = clock;
    }

    @GetMapping
    SignalHistory.Page history(@RequestParam(defaultValue = "") String symbol,
            @RequestParam(defaultValue = "") String outcome, @RequestParam(defaultValue = "24") int hours,
            @RequestParam(defaultValue = "1") int page) {
        if (symbol.length() > 80 || !OUTCOMES.contains(outcome) || hours < 1 || hours > 720
                || page < 1 || page > 100000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效的信号筛选条件");
        }
        Instant now = clock.instant();
        return history.page(symbol, outcome, now.minus(Duration.ofHours(hours)), now, page, 30);
    }

    @GetMapping("/replay")
    List<ProviderSignal> replay() {
        return providers.replay().stream()
                .sorted(Comparator.comparing(ProviderSignal::windowStart).reversed().thenComparing(ProviderSignal::symbol))
                .toList();
    }

    @GetMapping("/notification-test")
    NotificationTest.View notificationTest() {
        return providers.notificationTest();
    }

    @PostMapping("/notification-test/preview")
    NotificationTest.Preview previewNotificationTest(@RequestBody NotificationTest.Thresholds thresholds) {
        return providers.previewNotificationTest(thresholds);
    }

    @PostMapping("/notification-test")
    NotificationTest.Status armNotificationTest(@RequestBody NotificationTest.Thresholds thresholds) {
        return providers.armNotificationTest(thresholds);
    }

    @DeleteMapping("/notification-test")
    NotificationTest.View cancelNotificationTest() {
        return providers.cancelNotificationTest();
    }

    @ExceptionHandler(IntegrationException.class)
    ResponseEntity<Map<String, String>> integrationError(IntegrationException error) {
        return ResponseEntity.status(error.status).body(Map.of("message", error.getMessage()));
    }

}
