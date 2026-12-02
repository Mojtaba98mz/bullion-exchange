package io.github.mojtaba98mz.bullion.price.price;

public class PriceUnavailableException extends RuntimeException {

    public PriceUnavailableException(Metal metal) {
        super("No provider is available and no recent " + metal + " price is cached");
    }
}
