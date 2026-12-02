package io.github.mojtaba98mz.bullion.price.provider;

import java.util.List;

/** Providers in priority order: the first one is preferred, the rest are fallbacks. */
public record ProviderChain(List<ResilientProvider> providers) {

    public ProviderChain {
        if (providers.isEmpty()) {
            throw new IllegalArgumentException("At least one price provider must be configured");
        }
        providers = List.copyOf(providers);
    }
}
