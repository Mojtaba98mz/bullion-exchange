package io.github.mojtaba98mz.bullion.trading.hedge;

import java.math.BigDecimal;

public record HedgeFill(String fillId, BigDecimal pricePerGram) {
}
