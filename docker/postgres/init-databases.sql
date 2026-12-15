-- Runs once, on the very first start of the Postgres container (empty data volume).
-- One database per service, each owned by its own login role.
-- Dev-only passwords: in Kubernetes (milestone 8) these move into a Secret.

CREATE ROLE auction_svc WITH LOGIN PASSWORD 'auction_pw';
CREATE ROLE wallet_svc  WITH LOGIN PASSWORD 'wallet_pw';

CREATE DATABASE auctions_db OWNER auction_svc;
CREATE DATABASE wallets_db  OWNER wallet_svc;

-- By default every role may connect to every database. Take that away,
-- so "each service owns its database" is enforced by Postgres itself.
REVOKE CONNECT ON DATABASE auctions_db FROM PUBLIC;
REVOKE CONNECT ON DATABASE wallets_db  FROM PUBLIC;
GRANT  CONNECT ON DATABASE auctions_db TO auction_svc;
GRANT  CONNECT ON DATABASE wallets_db  TO wallet_svc;