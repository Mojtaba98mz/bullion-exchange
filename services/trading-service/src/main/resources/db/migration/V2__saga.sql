-- Milestone 2: every order is resumable. next_attempt_at is when the recovery job may next pick it up.
ALTER TABLE orders ADD COLUMN next_attempt_at   TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE orders ADD COLUMN attempts          INT         NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN hedge_valid_until TIMESTAMPTZ;
ALTER TABLE orders ADD COLUMN reject_reason     VARCHAR(32);
CREATE INDEX ix_orders_due ON orders (next_attempt_at) WHERE status NOT IN ('FILLED', 'REJECTED');
