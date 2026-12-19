
package com.example.auctionsystem.auction

import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

// A closed auction whose winner still has to pay: which hold to capture.
data class PendingCapture(val auctionId: Long, val holdId: UUID)

// Spring Data writes the implementation of this interface at startup. JpaRepository already gives
// findById, save, flush, ...; we only add the queries it cannot guess.
interface AuctionRepository : JpaRepository<AuctionEntity, Long> {

    // Loads the auction AND its bids in one query, while the transaction is still open.
    //
    // Why: `bids` is LAZY. GetAuction converts the auction to protobuf after AuctionService.get() has
    // returned, i.e. after the transaction (and its database connection) has closed. If bids were still
    // a lazy placeholder at that point, reading them would throw LazyInitializationException.
    // With this query they are already a real, filled list, so no database is needed any more.
    //
    // This is JPQL, not SQL: it names Kotlin classes and fields (AuctionEntity, a.bids), not tables.
    // Hibernate already knows how they join from the annotations, so no "ON ..." is needed.
    //   join fetch -> also fill the `bids` list from this join (overrides LAZY for this query only)
    //   left       -> still find an auction with zero bids (an inner join would drop it)
    //   :id        -> bound to the `id` parameter, sent separately from the SQL text (no SQL injection)
    //
    // Returns null when no auction has this id; AuctionService turns that into AuctionNotFoundException.
    @Query("select a from AuctionEntity a left join fetch a.bids where a.id = :id")
    fun findWithBidsById(id: Long): AuctionEntity?

    // All open auctions that have not ended yet, soonest-ending first, each with its bids.
    //
    // The same join fetch as above, for many auctions: ONE query instead of 1 + N
    // (1 for the auctions, then 1 more per auction the first time its lazy `bids` list is read).
    //
    // The join returns one row per bid (an auction with 3 bids comes back 3 times). Hibernate merges
    // rows with the same auction id into one AuctionEntity, so the list has no duplicates.
    //
    // Warning: don't add paging (Pageable / LIMIT) to a collection fetch. LIMIT would count bid rows,
    // not auctions, so Hibernate loads EVERYTHING and pages in memory (it logs a warning, HHH90003004).
    @Query(
        """
        select a from AuctionEntity a
        left join fetch a.bids
        where a.status = :status and a.endsAt > :now
        order by a.endsAt
        """,
    )
    fun findActiveWithBids(status: AuctionStatus, now: Instant): List<AuctionEntity>

    // Open auctions whose time is up, LOCKED for this transaction, at most `limit` of them.
    //
    // Native SQL, because JPQL has no way to say SKIP LOCKED.
    //   FOR UPDATE   -> lock the returned rows until this transaction ends. A bid committing at the same
    //                   moment has to wait, then fails its version check and sees CLOSED on its retry.
    //   SKIP LOCKED  -> rows another closer (another replica, milestone 8) has already locked are skipped
    //                   instead of waited for. Each closer grabs a different batch; none blocks.
    // Must run inside a transaction (the lock lives until commit).
    @Query(
        value = """
            SELECT * FROM auctions
            WHERE status = 'OPEN' AND ends_at <= :now
            ORDER BY ends_at
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun lockDueForClosing(now: Instant, limit: Int): List<AuctionEntity>

    // Closed auctions whose winner has not paid yet. No lock: the capture is a network call, and no
    // transaction may stay open during one. Capturing twice is harmless (the wallet ignores a repeat).
    // "select new ...": build PendingCapture objects straight from the columns, no entities.
    @Query(
        """
        select new com.example.auctionsystem.auction.PendingCapture(a.id, a.currentHoldId)
        from AuctionEntity a
        where a.status = :status and a.settledAt is null and a.currentHoldId is not null
        order by a.endsAt
        """,
    )
    fun findPendingCaptures(status: AuctionStatus, limit: Limit): List<PendingCapture>

    // One UPDATE statement, no entity loaded. @Modifying: this query changes data (needs a transaction).
    // "settledAt is null": marking twice changes nothing.
    @Modifying
    @Query("update AuctionEntity a set a.settledAt = :now where a.id = :id and a.settledAt is null")
    fun markSettled(id: Long, now: Instant): Int
}

interface BidRepository : JpaRepository<BidEntity, Long>