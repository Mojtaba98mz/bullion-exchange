package io.github.mojtaba98mz.bullion.price.provider;

import io.github.mojtaba98mz.bullion.price.price.Metal;

/** The provider answered, but with something we cannot use. Retrying the same provider will not help. */
public class InvalidProviderResponseException extends RuntimeException {

    public InvalidProviderResponseException(String provider, Metal metal) {
        super("Provider " + provider + " returned an incomplete quote for " + metal);
    }
}
