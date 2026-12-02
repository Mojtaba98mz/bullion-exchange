package io.github.mojtaba98mz.bullion.sim.lp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HedgeOrderControllerTest {

    record Fill(UUID fillId, UUID clientRef, String metal, String side, BigDecimal grams, BigDecimal pricePerGram,
                String status) {
    }

    @LocalServerPort
    int port;

    @Test
    void sameClientRefReturnsTheOriginalFill() {
        UUID clientRef = UUID.randomUUID();

        Fill first = hedge(clientRef, "10.0000");
        Fill second = hedge(clientRef, "10.0000");

        assertThat(first.status()).isEqualTo("FILLED");
        assertThat(first.clientRef()).isEqualTo(clientRef);
        assertThat(first.grams()).isEqualByComparingTo("10.0000");
        assertThat(first.pricePerGram()).isBetween(new BigDecimal("96.35"), new BigDecimal("96.55"));
        assertThat(second.fillId()).isEqualTo(first.fillId());
        assertThat(second.pricePerGram()).isEqualTo(first.pricePerGram());
    }

    @Test
    void differentClientRefsGetDifferentFills() {
        assertThat(hedge(UUID.randomUUID(), "1").fillId()).isNotEqualTo(hedge(UUID.randomUUID(), "1").fillId());
    }

    @Test
    void nonPositiveGramsIsBadRequest() {
        assertThatThrownBy(() -> hedge(UUID.randomUUID(), "0"))
                .isInstanceOf(HttpClientErrorException.BadRequest.class);
    }

    private Fill hedge(UUID clientRef, String grams) {
        return RestClient.create("http://localhost:" + port).post().uri("/v1/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("clientRef", clientRef, "metal", "XAU", "side", "BUY", "grams", new BigDecimal(grams),
                        "validUntil", Instant.now().plusSeconds(30)))
                .retrieve()
                .body(Fill.class);
    }
}
