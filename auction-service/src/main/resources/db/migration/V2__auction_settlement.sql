-- When the winner's money was taken (captured). NULL while the auction is open, and for a closed
-- auction whose capture has not succeeded yet. Auctions without bids are settled when they close.
ALTER TABLE auctions ADD COLUMN settled_at TIMESTAMPTZ;
-- The closing job looks for closed auctions that still have to be paid for.
CREATE INDEX idx_auctions_unsettled ON auctions (ends_at) WHERE status = 'CLOSED' AND settled_at IS NULL;