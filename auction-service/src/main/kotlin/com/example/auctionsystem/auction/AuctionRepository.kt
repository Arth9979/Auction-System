package com.example.auctionsystem.auction

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant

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
}

interface BidRepository : JpaRepository<BidEntity, Long>