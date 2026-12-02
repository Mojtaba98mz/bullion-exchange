-- Milestone 2: holds remember rejections, sells exist, and the LP and the house's P&L get accounts.

ALTER TABLE holds DROP CONSTRAINT holds_status_check;
ALTER TABLE holds ADD CONSTRAINT ck_holds_status CHECK (status IN ('HELD', 'CAPTURED', 'RELEASED', 'REJECTED'));

ALTER TABLE ledger_transactions DROP CONSTRAINT ledger_transactions_type_check;
ALTER TABLE ledger_transactions ADD CONSTRAINT ck_ledger_transactions_type CHECK (type IN ('DEPOSIT', 'BUY', 'SELL'));

-- The liquidity provider is the house's counterparty for every hedged trade: its balances are the house's position.
-- HOUSE-PNL collects the difference between what customers paid or received and what the hedge cost.
INSERT INTO accounts (id, owner_id, asset, type)
VALUES ('00000000-0000-0000-0000-0000000001e0', 'LP', 'EUR', 'HOUSE'),
       ('00000000-0000-0000-0000-0000000001a0', 'LP', 'XAU', 'HOUSE'),
       ('00000000-0000-0000-0000-0000000001a9', 'LP', 'XAG', 'HOUSE'),
       ('00000000-0000-0000-0000-0000000002e0', 'HOUSE-PNL', 'EUR', 'HOUSE');
