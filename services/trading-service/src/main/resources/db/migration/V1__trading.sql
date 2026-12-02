CREATE TABLE quotes
(
    id             UUID PRIMARY KEY,
    customer_id    VARCHAR(64)    NOT NULL,
    metal          VARCHAR(8)     NOT NULL CHECK (metal IN ('XAU', 'XAG')),
    side           VARCHAR(4)     NOT NULL CHECK (side IN ('BUY', 'SELL')),
    grams          NUMERIC(18, 4) NOT NULL CHECK (grams > 0),
    price_per_gram NUMERIC(18, 2) NOT NULL CHECK (price_per_gram > 0),
    total          NUMERIC(18, 2) NOT NULL CHECK (total > 0),
    expires_at     TIMESTAMPTZ    NOT NULL,
    created_at     TIMESTAMPTZ    NOT NULL
);

CREATE TABLE orders
(
    id                   UUID PRIMARY KEY,
    customer_id          VARCHAR(64)    NOT NULL,
    -- One order per quote: a second order for the same quote is refused, whatever its idempotency key.
    quote_id             UUID           NOT NULL REFERENCES quotes (id),
    idempotency_key      VARCHAR(255)   NOT NULL,
    metal                VARCHAR(8)     NOT NULL,
    side                 VARCHAR(4)     NOT NULL,
    grams                NUMERIC(18, 4) NOT NULL,
    total                NUMERIC(18, 2) NOT NULL,
    status               VARCHAR(16)    NOT NULL,
    hedge_fill_id        VARCHAR(64),
    hedge_price_per_gram NUMERIC(18, 2),
    created_at           TIMESTAMPTZ    NOT NULL,
    updated_at           TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_orders_quote UNIQUE (quote_id),
    -- Keys are the client's: two customers may well both send "order-1".
    CONSTRAINT uq_orders_idempotency_key UNIQUE (customer_id, idempotency_key)
);
