package io.github.mojtaba98mz.bullion.trading.hedge;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import io.github.mojtaba98mz.bullion.trading.TradingProperties;
import io.github.mojtaba98mz.bullion.trading.order.RejectReason;
import io.github.mojtaba98mz.bullion.trading.price.Metal;
import io.github.mojtaba98mz.bullion.trading.quote.Side;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** Every row of design §5's table: what each LP answer means. The client never throws. */
class LiquidityProviderClientTest {

    static final WireMockServer LP = new WireMockServer(wireMockConfig().dynamicPort());

    UUID ref;
    HedgeRequest request;
    LiquidityProviderClient client;

    @BeforeAll
    static void start() {
        LP.start();
    }

    @AfterAll
    static void stop() {
        LP.stop();
    }

    @BeforeEach
    void setUp() {
        LP.resetAll();
        ref = UUID.randomUUID();
        request = new HedgeRequest(ref, Metal.XAU, Side.BUY, new BigDecimal("10.0000"), Instant.now().plusSeconds(30));
        TradingProperties properties = new TradingProperties(new BigDecimal("0.005"), Duration.ofSeconds(10),
                Duration.ofSeconds(5), Duration.ofSeconds(2), new BigDecimal("10000"),
                new TradingProperties.Topics("prices.ticks", "ledger.commands", "ledger.replies", "trading.events"),
                new TradingProperties.LiquidityProvider(LP.baseUrl(), Duration.ofMillis(500), Duration.ofSeconds(2)),
                new TradingProperties.Hedge(Duration.ofSeconds(30), Duration.ofSeconds(2)),
                new TradingProperties.Recovery(true, Duration.ofSeconds(5), Duration.ofSeconds(60),
                        Duration.ofMinutes(2), 20));
        client = new LiquidityProviderClient(RestClient.builder(), properties, JsonMapper.builder().build());
    }

    @Test
    void verifiedFillIsFilled() {
        answer(lpOrder("FILLED", null, "10.0000"));

        assertThat(client.hedge(request)).isEqualTo(new HedgeOutcome.Filled("f-1", new BigDecimal("96.47")));
    }

    @Test
    void fillForOtherGramsIsUnknown() {
        answer(lpOrder("FILLED", null, "9.0000"));

        assertThat(client.hedge(request)).isInstanceOf(HedgeOutcome.Unknown.class);
    }

    @Test
    void rejectionIsRejectedWithItsReason() {
        answer(lpOrder("REJECTED", "SCRIPTED", "10.0000"));
        assertThat(client.hedge(request)).isEqualTo(new HedgeOutcome.Rejected(RejectReason.HEDGE_REJECTED));

        answer(lpOrder("REJECTED", "EXPIRED", "10.0000"));
        assertThat(client.hedge(request)).isEqualTo(new HedgeOutcome.Rejected(RejectReason.HEDGE_EXPIRED));
    }

    @Test
    void badRequestIsADefinitiveRejection() {
        answer(aResponse().withStatus(422));

        assertThat(client.hedge(request)).isEqualTo(new HedgeOutcome.Rejected(RejectReason.HEDGE_REJECTED));
    }

    @Test
    void unreadableLpAnswerIsTreatedAsUnknown() {
        answer(aResponse().withStatus(200).withHeader("Content-Type", "application/json"));
        assertThat(client.hedge(request)).isInstanceOf(HedgeOutcome.Unknown.class);

        answer(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("not json"));
        assertThat(client.hedge(request)).isInstanceOf(HedgeOutcome.Unknown.class);
    }

    @Test
    void timeoutsAndServerErrorsAreUnknown() {
        answer(lpOrder("FILLED", null, "10.0000").withFixedDelay(3000));
        assertThat(client.hedge(request)).isInstanceOf(HedgeOutcome.Unknown.class);

        for (int status : new int[]{500, 429, 404}) {
            answer(aResponse().withStatus(status));
            assertThat(client.hedge(request)).as("HTTP " + status).isInstanceOf(HedgeOutcome.Unknown.class);
        }
    }

    @Test
    void lookupOfAnUnknownOrderIsNotFound() {
        LP.stubFor(get(urlEqualTo("/v1/orders/" + ref)).willReturn(aResponse().withStatus(404)));
        assertThat(client.lookup(request)).isInstanceOf(HedgeOutcome.NotFound.class);

        LP.stubFor(get(urlEqualTo("/v1/orders/" + ref)).willReturn(aResponse().withStatus(500)));
        assertThat(client.lookup(request)).isInstanceOf(HedgeOutcome.Unknown.class);

        LP.stubFor(get(urlEqualTo("/v1/orders/" + ref)).willReturn(lpOrder("FILLED", null, "10.0000")));
        assertThat(client.lookup(request)).isEqualTo(new HedgeOutcome.Filled("f-1", new BigDecimal("96.47")));
    }

    @Test
    void lookupThatTheLpRefusesIsUnknownNotARejection() {
        for (int status : new int[]{400, 422}) {
            LP.stubFor(get(urlEqualTo("/v1/orders/" + ref)).willReturn(aResponse().withStatus(status)));
            assertThat(client.lookup(request)).as("lookup HTTP " + status).isInstanceOf(HedgeOutcome.Unknown.class);
        }
    }

    private void answer(ResponseDefinitionBuilder response) {
        LP.stubFor(post(urlEqualTo("/v1/orders")).willReturn(response));
    }

    private ResponseDefinitionBuilder lpOrder(String status, String reason, String grams) {
        boolean filled = "FILLED".equals(status);
        return aResponse().withHeader("Content-Type", "application/json").withBody("""
                {"clientRef":"%s","metal":"XAU","side":"BUY","grams":%s,"status":"%s","reason":%s,
                 "fillId":%s,"pricePerGram":%s}
                """.formatted(ref, grams, status, reason == null ? "null" : "\"" + reason + "\"",
                filled ? "\"f-1\"" : "null", filled ? "96.47" : "null"));
    }
}
