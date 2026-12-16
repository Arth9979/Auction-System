-- One row per user. A row is created by the first deposit.
CREATE TABLE wallets (
    user_id       TEXT   PRIMARY KEY,
    balance_cents BIGINT NOT NULL CHECK (balance_cents >= 0),
    held_cents    BIGINT NOT NULL CHECK (held_cents >= 0),
    -- The database itself refuses to hold more money than the wallet has.
    CHECK (held_cents <= balance_cents)
);

-- One row per reservation. The id is chosen by the caller and is the idempotency key:
-- a retried ReserveFunds with the same id finds this row instead of reserving again.
CREATE TABLE holds (
    id           UUID        PRIMARY KEY,
    user_id      TEXT        NOT NULL REFERENCES wallets (user_id),
    amount_cents BIGINT      NOT NULL CHECK (amount_cents > 0),
    -- Only for tracing: auctions live in another database, so there is no foreign key.
    auction_id   BIGINT      NOT NULL,
    status       TEXT        NOT NULL CHECK (status IN ('HELD', 'RELEASED', 'CAPTURED')),
    created_at   TIMESTAMPTZ NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_holds_user_id ON holds (user_id);