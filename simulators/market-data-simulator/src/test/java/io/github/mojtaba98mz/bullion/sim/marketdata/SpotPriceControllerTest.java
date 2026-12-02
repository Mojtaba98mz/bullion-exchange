package io.github.mojtaba98mz.bullion.sim.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SpotPriceControllerTest {

    record SpotPrice(String metal, BigDecimal price, String currency, String timestamp) {
    }

    @LocalServerPort
    int port;

    @Test
    void spotPriceStaysWithinFivePercentOfTheBasePrice() {
        RestClient client = RestClient.create("http://localhost:" + port);
        for (int i = 0; i < 1_000; i++) {
            SpotPrice spot = client.get().uri("/v1/spot/XAU").retrieve().body(SpotPrice.class);
            assertThat(spot.metal()).isEqualTo("XAU");
            assertThat(spot.currency()).isEqualTo("EUR");
            assertThat(spot.timestamp()).isNotBlank();
            assertThat(spot.price()).isBetween(new BigDecimal("2850.00"), new BigDecimal("3150.00"));
        }
    }

    @Test
    void unknownMetalIsNotFound() {
        assertThatThrownBy(() -> RestClient.create("http://localhost:" + port)
                .get().uri("/v1/spot/XPT").retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.NotFound.class);
    }
}
