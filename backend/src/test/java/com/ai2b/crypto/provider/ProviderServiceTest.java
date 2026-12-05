package com.ai2b.crypto.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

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

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@Transactional
class ProviderServiceTest {
    private static final String SYMBOL = "BTCUSDT_PERP.A";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-05T08:02:00Z"), ZoneOffset.UTC);
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SignalHistory signalHistory;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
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
    void evaluatesOnlyAlignedClosedSamplesAndDoesNotInventBuyVolume() throws Exception {
        var service = service("", "dummy-coinalyze");
        long target = Instant.parse("2026-12-05T07:55:00Z").getEpochSecond();
        var coverage = mapper.readTree("""
                [{"symbol":"BTCUSDT_PERP.A","base_asset":"BTC","is_perpetual":true,"has_ohlcv_data":true}]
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
        assertThat(overview.signals()).containsExactly(
                new ProviderSignal(SYMBOL, "MATCH", Instant.ofEpochSecond(target), "2", "0.05", 1, "COMPLETE",
                        new ProviderSignal.Evidence("20", java.util.Collections.nCopies(12, "10"), "100", "105")));
        var before = Instant.ofEpochSecond(target - 300);
        var after = Instant.ofEpochSecond(target + 300);
        var recorded = signalHistory.page(SYMBOL, "MATCH", before, after, 1, 30);
        assertThat(recorded.items()).hasSize(1);
        assertThat(recorded.items().getFirst().signal()).isEqualTo(overview.signals().getFirst());
        service.collectFutures();
        assertThat(service("","dummy-coinalyze").replay()).contains(overview.signals().getFirst());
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

    private ProviderService service(String gecko, String coinalyze) {
        return new ProviderService(http, mapper, jdbc, CLOCK, signalHistory, gecko, coinalyze, SYMBOL);
    }
}
