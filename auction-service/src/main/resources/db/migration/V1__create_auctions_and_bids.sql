CREATE TABLE auctions (
    id                   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title                TEXT        NOT NULL,
    seller_id            TEXT        NOT NULL,
    starting_price_cents BIGINT      NOT NULL CHECK (starting_price_cents > 0),
    min_increment_cents  BIGINT      NOT NULL CHECK (min_increment_cents > 0),
    ends_at              TIMESTAMPTZ NOT NULL,
    status               TEXT        NOT NULL CHECK (status IN ('OPEN', 'CLOSED')),
    current_price_cents  BIGINT      NOT NULL,
    current_winner_id    TEXT,
    current_hold_id      UUID,
    version              BIGINT      NOT NULL
);

-- The closing job (milestone 6) looks for OPEN auctions past their end time.
CREATE INDEX idx_auctions_open_ends_at ON auctions (ends_at) WHERE status = 'OPEN';

-- The link between the tables lives here, in bids: a column holds one value and an auction has many
-- bids, so the "many" side points to the "one" side. auctions has no column for bids.
CREATE TABLE bids (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Foreign key: Postgres refuses a bid whose auction does not exist, and refuses to delete an
    -- auction that still has bids. Hibernate does not read this; it learns the link from the
    -- @ManyToOne/@JoinColumn annotations in BidEntity. Both are needed: annotations for navigation in
    -- Kotlin, this constraint for data integrity.
    auction_id   BIGINT      NOT NULL REFERENCES auctions (id),
    bidder_id    TEXT        NOT NULL,
    amount_cents BIGINT      NOT NULL CHECK (amount_cents > 0),
    hold_id      UUID        NOT NULL UNIQUE,
    placed_at    TIMESTAMPTZ NOT NULL
);

-- Postgres does not index foreign keys automatically; "bids of auction X" needs this.
CREATE INDEX idx_bids_auction_id ON bids (auction_id);