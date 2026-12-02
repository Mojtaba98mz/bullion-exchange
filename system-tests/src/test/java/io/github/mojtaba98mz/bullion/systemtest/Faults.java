package io.github.mojtaba98mz.bullion.systemtest;

import java.io.IOException;
import java.time.Duration;

import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.ToxicDirection;

/** Network faults between trading-service and the LP, through Toxiproxy's {@code lp} proxy. */
final class Faults {

    private static final ToxiproxyClient TOXIPROXY = new ToxiproxyClient("localhost", 8474);

    private Faults() {
    }

    /** The LP processes requests at once, but its answers reach trading-service only after {@code latency}. */
    static void slowResponses(Duration latency) {
        try {
            lp().toxics().latency("slow-responses", ToxicDirection.DOWNSTREAM, latency.toMillis());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Connections to the LP are refused: requests never arrive. */
    static void cutLp() {
        try {
            lp().disable();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void restoreLp() {
        try {
            lp().enable();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void clear() {
        try {
            Proxy lp = lp();
            lp.enable();
            for (var toxic : lp.toxics().getAll()) {
                toxic.remove();
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Proxy lp() throws IOException {
        return TOXIPROXY.getProxy("lp");
    }
}
