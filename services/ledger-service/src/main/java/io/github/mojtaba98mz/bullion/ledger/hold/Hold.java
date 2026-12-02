package io.github.mojtaba98mz.bullion.ledger.hold;

import java.math.BigDecimal;
import java.util.UUID;

public record Hold(UUID id, UUID orderId, UUID accountId, BigDecimal amount, HoldStatus status) {
}
