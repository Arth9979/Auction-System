# Auction System

A real-time auction and bidding backend built from three Kotlin/Spring Boot microservices that talk over gRPC.
It's a learning project: each tool in the stack does a real job, because bidding creates real problems —
race conditions, a business transaction spanning two services, live streams, and scaling across pods.

- Users deposit money into a wallet.
- Sellers create auctions (starting price, minimum increment, end time).
- Users bid. The bid amount is **held** in the bidder's wallet. When someone outbids them, the hold is released.
- Watchers get **live bid updates** (Server-Sent Events).
- Two simultaneous bids: exactly one wins, the other is rejected and its hold is undone.
- When an auction ends, it closes and the winner's hold becomes a payment.
- No auth: the user is identified by an `X-User-Id` header. No UI: use curl or a browser.

## Architecture

```mermaid
flowchart LR
    client(["curl / browser"])

    gateway["gateway-service :8080<br/>REST + SSE, no database"]
    auction["auction-service :9091<br/>auctions, bids, rules"]
    wallet["wallet-service :9092<br/>balances, holds"]

    subgraph pg ["Postgres 18, one server"]
        adb[("auctions_db<br/>owner: auction_svc")]
        wdb[("wallets_db<br/>owner: wallet_svc")]
    end

    client -- "HTTP JSON, SSE" --> gateway
    gateway -- "gRPC AuctionService" --> auction
    gateway -- "gRPC Deposit, GetBalance" --> wallet
    auction -- "gRPC Reserve, Release, Capture" --> wallet
    auction -- "JPA, Flyway" --> adb
    wallet -- "JPA, Flyway" --> wdb
```

**Each service owns its data.** No service reads another service's database; it goes through that service's gRPC API.
Postgres enforces this too: each service logs in with its own role, and `CONNECT` on each database is revoked
from everyone else (`docker/postgres/init-databases.sql`).

### gateway-service — the front door
- Public REST + SSE API; translates each request into an internal gRPC call.
- Reads `X-User-Id` and fills it into requests (`bidder_id`, `seller_id`). It's the trust boundary — clients never set these themselves.
- Maps gRPC status codes to HTTP problem details:
  `INVALID_ARGUMENT`→400, `NOT_FOUND`→404, `FAILED_PRECONDITION`→409/422, `ABORTED`→409, `DEADLINE_EXCEEDED`→504.
- Turns the `WatchAuction` gRPC stream into SSE, because browsers can't speak raw gRPC.
- Has no database on purpose: no JPA dependency, so there's no DataSource to configure.

### auction-service — the rules
- Auctions and bids in `auctions_db`.
- gRPC **server** for the gateway, gRPC **client** of the wallet.
- `@Version` optimistic locking with retry, so concurrent bids can't overwrite each other.
- `WatchAuction` server stream: first a snapshot, then one event per change.
- `@Scheduled` closing job using `FOR UPDATE SKIP LOCKED`, so with 2 replicas each auction is closed exactly once.

### wallet-service — the money
- Balances and holds in `wallets_db`. `available = balance − held`.
- `ReserveFunds` → hold `HELD`; `ReleaseFunds` → `RELEASED` (outbid); `CaptureFunds` → `CAPTURED` (won).
- **Idempotent by hold ID**: the caller picks the UUID before the first attempt, so a retried request
  finds the existing hold instead of reserving twice.
- Knows nothing about auctions; `auction_id` on a hold is only for traceability.

## Data model

Two databases. Within each, relationships are real foreign keys. **Between them** there's no foreign key —
the only link is the `hold_id` value, which auction-service stores and wallet-service owns (dotted lines).

```mermaid
erDiagram
    AUCTIONS ||--o{ BIDS : "has"
    WALLETS ||--o{ HOLDS : "has"
    BIDS |o..|| HOLDS : "hold_id, cross-service, no FK"
    AUCTIONS |o..o| HOLDS : "current_hold_id"

    AUCTIONS {
        bigint id PK
        text title
        text seller_id
        bigint starting_price_cents
        bigint min_increment_cents
        timestamptz ends_at
        text status "OPEN or CLOSED"
        bigint current_price_cents
        text current_winner_id "null until first bid"
        uuid current_hold_id "hold of the leading bid"
        bigint version "optimistic lock"
    }
    BIDS {
        bigint id PK
        bigint auction_id FK
        text bidder_id
        bigint amount_cents
        uuid hold_id UK
        timestamptz placed_at
    }
    WALLETS {
        text user_id PK
        bigint balance_cents
        bigint held_cents
        bigint version
    }
    HOLDS {
        uuid id PK "idempotency key"
        text user_id FK
        bigint amount_cents
        bigint auction_id "no FK, other database"
        text status "HELD, RELEASED or CAPTURED"
    }
```

| Database | Tables | Owner role | Status |
|---|---|---|---|
| `auctions_db` | `auctions`, `bids` (+ `flyway_schema_history`) | `auction_svc` | built (milestone 1) |
| `wallets_db` | `wallets`, `holds` | `wallet_svc` | planned (milestone 3) |

Schema notes:
- Money is `BIGINT` cents everywhere (`int64` in proto, `Long` in Kotlin). Floating point can't represent most decimals exactly.
- Times are `TIMESTAMPTZ` (an absolute instant, matching Kotlin `Instant`), truncated to microseconds because that's Postgres's precision.
- `CHECK` constraints (positive prices, valid status) are a second line of defence behind the code.
- `bids.hold_id` is `UNIQUE`: one hold can never back two bids.
- Partial index `auctions(ends_at) WHERE status = 'OPEN'` for the closing job; index on `bids(auction_id)`, because Postgres doesn't index foreign keys automatically.
- The schema is created by **Flyway** migrations (`src/main/resources/db/migration`), never by Hibernate (`ddl-auto=validate`).
  Migrations that have already run are never edited; changes go in a new `V<n>__...sql`.

## The bid flow (a simple saga)

A bid changes two databases, and no single transaction can cover both. So the flow is a sequence of
local steps, each with a compensating step if a later one fails.

```mermaid
sequenceDiagram
    autonumber
    participant C as curl
    participant G as gateway
    participant A as auction-service
    participant DB as auctions_db
    participant W as wallet-service

    C->>G: POST /auctions/42/bids, X-User-Id alice
    G->>A: PlaceBid(42, alice, 50000)
    A->>DB: pre-check, read only
    A->>W: ReserveFunds(alice, 50000, holdId) with deadline
    W-->>A: hold HELD
    loop up to 3 attempts on version conflict
        A->>DB: short tx: re-read, re-check, insert bid, update where version matches
    end
    alt lost the race
        A->>W: ReleaseFunds(holdId), compensation
        A-->>G: ABORTED
        G-->>C: 409 Conflict
    else accepted
        A->>W: ReleaseFunds(previous winner hold)
        Note over A: publish BidPlaced to watchers
        A-->>G: PlaceBidResponse
        G-->>C: 201 Created
    end
```

1. **Pre-check (read only).** A hopeless bid is rejected (`FAILED_PRECONDITION`) before anyone's money is touched.
2. **Reserve funds** with a deadline. **No database transaction is open during a gRPC call**: a slow wallet would
   otherwise hold a pooled connection, and under load the pool runs dry and the whole service stalls.
3. **Short transaction**: read the auction again, re-check the rules, insert the bid, update the auction.
   Hibernate writes `UPDATE auctions ... WHERE id = ? AND version = ?`. If another bid committed first, 0 rows match,
   the transaction rolls back, and the attempt is retried with a fresh read (up to 3 times).
   If the bid is no longer high enough, it lost a race: release its hold and return `ABORTED`.
4. **After commit**: release the previous winner's hold, publish a live event.

**Why optimistic locking:** Postgres's default isolation (READ COMMITTED) doesn't prevent a *lost update* — two bids
both read price 400, both write, the second silently overwrites the first. `@Version` detects that at write time
without holding locks while we wait (including on the wallet call). Without it, the concurrency test lets
**9 of 20 same-amount bidders "win"** one auction.

**Pre-check vs re-check → two status codes:** too low on arrival → `FAILED_PRECONDITION` ("your bid is wrong");
fine on arrival but beaten while being processed → `ABORTED` ("you lost a race, you may retry").

**Known gap, kept on purpose:** if step 4's release fails, it is only logged; the previous winner's money stays held.
The proper fix is a transactional outbox or a reconciler (deferred).

## API

REST (gateway, planned):

| Method | Path | Purpose |
|---|---|---|
| POST | `/wallets/{user}/deposit` | add money |
| GET | `/wallets/{user}` | balance, held, available |
| POST | `/auctions` | create an auction |
| GET | `/auctions` | list active auctions |
| GET | `/auctions/{id}` | one auction with its bids |
| POST | `/auctions/{id}/bids` | place a bid |
| GET | `/auctions/{id}/stream` | live updates (SSE) |

gRPC contracts (`proto/src/main/proto/auctionsystem/...`):
- **AuctionService**: CreateAuction, GetAuction, ListActiveAuctions, PlaceBid, WatchAuction (server stream)
- **WalletService**: Deposit, GetBalance, ReserveFunds, ReleaseFunds, CaptureFunds

Contract decisions:
- Errors are gRPC status codes, not `success`/`error` fields, so the gateway's error mapping is one table.
- Enums start with `X_UNSPECIFIED = 0`, so a forgotten value reads as "missing", not as a real state.
- `optional` on `current_winner_id`/`winner_id` gives `has...()`, so "no winner" differs from `""`.
- `WatchAuction` sends a **snapshot first**. The server subscribes to live events *before* reading the snapshot,
  so no bid can fall into a gap between "get state" and "start listening".
- Field numbers are never reused or renumbered (the wire format carries numbers, not names); packages are versioned (`v1`).

## Tech stack

Kotlin 2.4.21 · JDK 21 · Gradle 9.9.3 (Kotlin DSL, multi-module, version catalog) · Spring Boot 4.2.0 ·
gRPC 1.84.1 + grpc-kotlin 1.5.0 · protobuf 4.36.2 · Postgres 18 · Hibernate/JPA · Flyway · Testcontainers ·
Docker / docker compose · Kubernetes (minikube)

## Project layout

```
proto/              .proto contracts -> generated messages, Kotlin DSL builders and coroutine stubs (shared library)
auction-service/    auctions + bids, gRPC server (9091) and wallet client
wallet-service/     balances + holds, gRPC server (9092)
gateway-service/    REST + SSE (8080), gRPC client of both services
docker/postgres/    init script: two databases, one role per service
gradle/libs.versions.toml   every library and plugin version in one place
docker-compose.yaml
k8s/                (milestone 8)
```

Code layers inside a service:
- **gRPC adapter** (`*GrpcService`): validates request shape (`INVALID_ARGUMENT`), maps business exceptions to status codes, runs blocking DB work on `Dispatchers.IO`
- **services** (`AuctionService`, `BidService`): transactions and the retry flow (`TransactionTemplate`, so the transaction boundary is explicit)
- **entities** (`AuctionEntity`): the business rules, next to the data they protect

## Running locally

Requires Docker Desktop and JDK 21.

```powershell
docker compose up -d --wait          # Postgres 18 with auctions_db and wallets_db
.\gradlew build                      # compiles everything and runs the tests (Testcontainers needs Docker)
.\gradlew :auction-service:bootRun   # gRPC on localhost:9091
```

- Init scripts only run on an **empty** volume. After changing `init-databases.sql`: `docker compose down -v` (deletes all data).
- Gradle runs JVMs in **UTC** (root `build.gradle.kts`). Windows reports India as `Asia/Calcutta`, an old alias that
  the Postgres 18 image rejects when the JDBC driver sends it on connect.