package com.ai2b.crypto.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.ai2b.crypto.integration.IntegrationClients;
import com.ai2b.crypto.integration.IntegrationService;

import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@Transactional
class ProviderServiceTest {
    private static final String SYMBOL = "BTWUSDT_PERP.A";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-05T08:02:00Z"), ZoneOffset.UTC);
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SignalHistory signalHistory;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private IntegrationService integrations;
    @Autowired private TransactionTemplate transactions;
    private final ProviderHttpClient http = mock(ProviderHttpClient.class);

    @Test
    void reportsSetupStateThroughApi() throws Exception {
        mvc.perform(get("/api/v1/market-providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.feeds[0].provider").value("CoinGecko"))
                .andExpect(jsonPath("$.feeds[0].attempt.status").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.signals[0].outcome").value("UNKNOWN"));
    }

    @Test
    void unconfiguredProvidersDoNotMakeNetworkRequests() {
        var service = service("", "");
        service.collectCoins();
        service.collectFutures();
        verifyNoInteractions(http);
        assertThat(service.overview(false).feeds()).allMatch(feed -> feed.attempt().status().equals("NOT_CONFIGURED"));
    }

    @Test
    void preservesSnapshotWhenRateLimitedAndDoesNotExposeKey() throws Exception {
        var service = service("dummy-gecko", "");
        var previous = mapper.readTree("""
                [{"id":"bitcoin","symbol":"btc","current_price":123.25,"last_updated":"2026-12-05T08:00:00Z"}]
                """);
        when(http.get(any(), eq("x-cg-demo-api-key"), eq("dummy-gecko"))).thenReturn(previous)
                .thenThrow(new ProviderHttpClient.Failure("供应商 HTTP 429", 750));
        service.collectCoins();
        service.collectCoins();
        var feed = service.overview(false).feeds().getFirst();
        assertThat(feed.snapshot().data().get(0).path("current_price").asText()).isEqualTo("123.25");
        assertThat(feed.attempt().retryAt()).isEqualTo(CLOCK.instant().plusSeconds(750));
        assertThat(mapper.writeValueAsString(service.overview(false))).doesNotContain("dummy-gecko");
    }

    @Test
    void scansBtwAndExposesItsAutomaticTelegramReceipt() throws Exception {
        var service = new ProviderService(http, mapper, jdbc, CLOCK, signalHistory, "", "dummy-coinalyze",
                "BTCUSDT_PERP.A,ETHUSDT_PERP.A,SOLUSDT_PERP.A,XRPUSDT_PERP.A,BNBUSDT_PERP.A,"
                        + "DOGEUSDT_PERP.A,ADAUSDT_PERP.A," + SYMBOL);
        integrations.save("TELEGRAM", new IntegrationService.Update(integrations.config("TELEGRAM").version(),
                true, Map.of("chatId", "-123", "minimumSeverity", "P1", "includeEvidence", true),
                "123456789:abcdefghijklmnopqrstuvw", false));
        long target = Instant.parse("2026-12-05T07:55:00Z").getEpochSecond();
        var coverage = mapper.readTree("""
                [{"symbol":"BTWUSDT_PERP.A","base_asset":"BTW","is_perpetual":true,"has_ohlcv_data":true}]
                """);
        var candles = mapper.createArrayNode();
        for (int i = 12; i >= -1; i--) {
            candles.add(mapper.createObjectNode().put("t", target - i * 300L)
                    .put("o", 100).put("h", 102).put("l", 99).put("c", 101).put("v", i == 0 ? 20 : 10));
        }
        var interest = mapper.createArrayNode();
        for (int i = 1; i >= 0; i--) {
            interest.add(mapper.createObjectNode().put("t", target - i * 300L)
                    .put("o", 100).put("h", 105).put("l", 100).put("c", i == 0 ? 105 : 100));
        }
        when(http.get(any(), eq("api_key"), eq("dummy-coinalyze"))).thenAnswer(call -> {
            HttpUrl url = call.getArgument(0);
            return switch (url.encodedPath()) {
                case "/v1/future-markets" -> coverage;
                case "/v1/ohlcv-history" -> mapper.createArrayNode().add(
                        mapper.createObjectNode().put("symbol", SYMBOL).set("history", candles));
                case "/v1/open-interest-history" -> {
                    assertThat(url.queryParameter("convert_to_usd")).isEqualTo("true");
                    assertThat(url.queryParameter("to")).isEqualTo(Long.toString(target));
                    yield mapper.createArrayNode().add(
                            mapper.createObjectNode().put("symbol", SYMBOL).set("history", interest));
                }
                default -> mapper.createArrayNode();
            };
        });
        service.collectFutures();
        var overview = service.overview(false);
        assertThat(overview.signals()).hasSize(8);
        var match = new ProviderSignal(SYMBOL, "MATCH", Instant.ofEpochSecond(target), "2", "0.05", 1, "COMPLETE",
                        new ProviderSignal.Evidence("20", java.util.Collections.nCopies(12, "10"), "100", "105"));
        assertThat(overview.signals()).contains(match);
        var before = Instant.ofEpochSecond(target - 300);
        var after = Instant.ofEpochSecond(target + 300);
        var recorded = signalHistory.page(SYMBOL, "MATCH", before, after, 1, 30);
        assertThat(recorded.items()).hasSize(1);
        assertThat(recorded.items().getFirst().signal()).isEqualTo(match);
        assertThat(recorded.items().getFirst().delivery().status()).isEqualTo("PENDING");
        var telegram = mock(IntegrationClients.class);
        when(telegram.telegramSend(any(), eq("-123"), contains(SYMBOL))).thenReturn("telegram:42");
        new SignalTelegramWorker(jdbc, transactions, integrations, telegram, CLOCK, true).runOnce();
        verify(telegram).telegramSend(any(), eq("-123"), contains(SYMBOL));
        var delivery = signalHistory.page(SYMBOL, "MATCH", before, after, 1, 30).items().getFirst().delivery();
        assertThat(delivery.status()).isEqualTo("SENT");
        assertThat(delivery.messageId()).isEqualTo("telegram:42");
        service.collectFutures();
        assertThat(service("","dummy-coinalyze").replay()).contains(match);
        assertThat(signalHistory.page(SYMBOL, "", before, after, 1, 30).total()).isEqualTo(1);
        var snapshot = overview.feeds().stream().filter(feed -> feed.id().equals("ohlcv-history"))
                .findFirst().orElseThrow().snapshot();
        assertThat(snapshot.data().get(0).path("history").size()).isEqualTo(13);
        var summary = service.overview(true);
        assertThat(summary.signals()).isEqualTo(overview.signals());
        assertThat(summary.feeds().stream().filter(feed -> feed.id().equals("ohlcv-history"))
                .findFirst().orElseThrow().snapshot().data()).isNull();
        assertThat(snapshot.data().get(0).path("history").get(12).has("bv")).isFalse();
        assertThat(ProviderSignal.evaluate(List.of(SYMBOL), overview.feeds(), CLOCK.instant().plusSeconds(300))
                .getFirst().outcome()).isEqualTo("UNKNOWN");
    }

    @Test
    void seedsTheDeploymentListAndPersistsDirectoryEditsAcrossInstances() throws Exception {
        String path = "/api/v1/market-providers/scan";
        mvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.limit").value(16))
                .andExpect(jsonPath("$.entries[0].symbol").value("BTCUSDT_PERP.A"));
        jdbc.update("INSERT INTO market_provider_snapshot (feed, collected_at, payload) VALUES (?,?,?)",
                ProviderService.COVERAGE, java.sql.Timestamp.from(CLOCK.instant()), """
                        [{"symbol":"BTWUSDT_PERP.A","exchange":"A","base_asset":"BTW","quote_asset":"USDT","has_ohlcv_data":true},
                         {"symbol":"BTWUSD_PERP.0","exchange":"0","base_asset":"BTW","quote_asset":"USD","has_ohlcv_data":true}]
                        """);
        mvc.perform(get(path + "/markets").param("q", "btw")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].symbol").value("BTWUSDT_PERP.A"));
        String update = """
                {"version":0,"entries":[{"symbol":"BTCUSDT_PERP.A","enabled":false},{"symbol":"BTWUSDT_PERP.A","enabled":true}]}
                """;
        mvc.perform(put(path).contentType("application/json").content(update.replace("BTWUSDT_PERP.A", "UNKNOWN.A")))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path).contentType("application/json").content(update))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.entries[0].enabled").value(false));
        mvc.perform(put(path).contentType("application/json").content(update)).andExpect(status().isConflict());

        var oldWindow = Instant.ofEpochSecond(ProviderSignal.latestClosedWindow(CLOCK.instant()) - 300);
        signalHistory.record(List.of(new ProviderSignal("BTCUSDT_PERP.A", "NO_MATCH", oldWindow,
                "1", "0", 1, "COMPLETE", null)), oldWindow.plusSeconds(300));
        var restarted = new ProviderService(http, mapper, jdbc, CLOCK, signalHistory, "", "dummy-coinalyze", "ETHUSDT_PERP.A");
        assertThat(restarted.overview(false).symbols()).containsExactly("BTWUSDT_PERP.A");
        when(http.get(any(), eq("api_key"), eq("dummy-coinalyze"))).thenAnswer(call -> {
            HttpUrl url = call.getArgument(0);
            if (!url.encodedPath().endsWith("/future-markets")) {
                assertThat(url.queryParameter("symbols")).isEqualTo("BTWUSDT_PERP.A");
            }
            return mapper.createArrayNode();
        });
        restarted.collectFutures();
        assertThat(signalHistory.page("BTCUSDT_PERP.A", "", CLOCK.instant().minusSeconds(900), CLOCK.instant(), 1, 30).total())
                .isEqualTo(1);
        assertThat(signalHistory.page("BTWUSDT_PERP.A", "UNKNOWN", CLOCK.instant().minusSeconds(600), CLOCK.instant(), 1, 30).total())
                .isEqualTo(1);
    }

    private ProviderService service(String gecko, String coinalyze) {
        return new ProviderService(http, mapper, jdbc, CLOCK, signalHistory, gecko, coinalyze, SYMBOL);
    }
}
