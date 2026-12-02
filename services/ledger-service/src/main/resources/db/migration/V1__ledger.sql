CREATE TABLE accounts
(
    id        UUID PRIMARY KEY,
    owner_id  VARCHAR(64)    NOT NULL,
    asset     VARCHAR(8)     NOT NULL CHECK (asset IN ('EUR', 'XAU', 'XAG')),
    type      VARCHAR(16)    NOT NULL CHECK (type IN ('CUSTOMER', 'HOUSE')),
    -- Sum of the account's postings: what it owns.
    balance   NUMERIC(24, 8) NOT NULL DEFAULT 0,
    -- Balance minus funds held for in-flight orders: what it can still commit.
    available NUMERIC(24, 8) NOT NULL DEFAULT 0,
    CONSTRAINT uq_accounts_owner_asset UNIQUE (owner_id, asset),
    -- Last line of defence: even a buggy code path cannot overdraw a customer or hold more than they own.
    CONSTRAINT ck_accounts_customer_funds CHECK (type <> 'CUSTOMER' OR (available >= 0 AND available <= balance))
);

CREATE TABLE ledger_transactions
(
    id         UUID PRIMARY KEY,
    type       VARCHAR(16)  NOT NULL CHECK (type IN ('DEPOSIT', 'BUY')),
    -- What caused it ("deposit:<idempotency key>", "order:<order id>"); unique, so nothing is booked twice.
    reference  VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_ledger_transactions_reference UNIQUE (reference)
);

-- Append-only. Balances are a cache of SUM(amount) per account; postings are the source of truth.
CREATE TABLE postings
(
    id             UUID PRIMARY KEY,
    transaction_id UUID           NOT NULL REFERENCES ledger_transactions (id),
    account_id     UUID           NOT NULL REFERENCES accounts (id),
    asset          VARCHAR(8)     NOT NULL,
    amount         NUMERIC(24, 8) NOT NULL CHECK (amount <> 0)
);
CREATE INDEX ix_postings_account_id ON postings (account_id);
CREATE INDEX ix_postings_transaction_id ON postings (transaction_id);

-- Funds set aside for an order between "reserve" and "book" (or "release").
CREATE TABLE holds
(
    id         UUID PRIMARY KEY,
    order_id   UUID           NOT NULL,
    account_id UUID           NOT NULL REFERENCES accounts (id),
    amount     NUMERIC(24, 8) NOT NULL CHECK (amount > 0),
    status     VARCHAR(16)    NOT NULL CHECK (status IN ('HELD', 'CAPTURED', 'RELEASED')),
    created_at TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_holds_order UNIQUE (order_id)
);

-- The platform's own books. They take the other side of every customer trade and may go negative.
INSERT INTO accounts (id, owner_id, asset, type)
VALUES ('00000000-0000-0000-0000-00000000e0e0', 'HOUSE', 'EUR', 'HOUSE'),
       ('00000000-0000-0000-0000-00000000a0a0', 'HOUSE', 'XAU', 'HOUSE'),
       ('00000000-0000-0000-0000-00000000a9a9', 'HOUSE', 'XAG', 'HOUSE');
