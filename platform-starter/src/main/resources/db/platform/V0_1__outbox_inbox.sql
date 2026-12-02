-- Shared by every service that owns a database. Versioned 0.1 so it always runs before the service's own V1.

-- Messages waiting to be published. Written in the same transaction as the change they describe.
CREATE TABLE outbox_messages
(
    id            UUID PRIMARY KEY,
    topic         VARCHAR(128) NOT NULL,
    message_key   VARCHAR(128) NOT NULL,
    message_type  VARCHAR(64)  NOT NULL,
    payload       TEXT         NOT NULL,
    -- Propagation headers (traceparent, ...) of the request that wrote the message, so the consumer continues
    -- that trace instead of the relay's.
    trace_context TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ
);
-- Only unpublished rows are ever scanned, so the index stays small however long the table grows.
CREATE INDEX ix_outbox_unpublished ON outbox_messages (created_at) WHERE published_at IS NULL;

-- Ids of messages a consumer has already applied. Recorded in the same transaction as the effect.
CREATE TABLE inbox_messages
(
    consumer    VARCHAR(64) NOT NULL,
    message_id  UUID        NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, message_id)
);
