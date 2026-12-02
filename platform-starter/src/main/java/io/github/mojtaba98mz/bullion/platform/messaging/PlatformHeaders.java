package io.github.mojtaba98mz.bullion.platform.messaging;

/** Kafka headers every message on the platform carries. */
public final class PlatformHeaders {

    /** Unique per message; consumers deduplicate on it. */
    public static final String MESSAGE_ID = "message-id";

    /** Simple name of the payload record, e.g. {@code ReserveFunds}. */
    public static final String MESSAGE_TYPE = "message-type";

    private PlatformHeaders() {
    }
}
