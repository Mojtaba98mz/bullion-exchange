package io.github.mojtaba98mz.bullion.platform.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param pollIntervalMs pause between relay runs
 * @param batchSize      rows one relay run claims at most
 */
@ConfigurationProperties("platform.outbox")
public record OutboxProperties(@DefaultValue("200") long pollIntervalMs, @DefaultValue("100") int batchSize) {
}
