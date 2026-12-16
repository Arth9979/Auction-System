
package com.example.auctionsystem.auction

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.Clock

@Service
class AuctionService(private val auctions: AuctionRepository, private val clock: Clock,) {

    private val log = LoggerFactory.getLogger(AuctionService::class.java)

    // @Transactional: Spring opens a transaction (borrows a database connection) when the method
    // starts, commits when it returns normally, and rolls back if it throws.
    @Transactional
    fun create(
        sellerId: String,
        title: String,
        startingPriceCents: Long,
        minIncrementCents: Long,
        endsAt: Instant,
    ): AuctionEntity {
        val saved = auctions.save(AuctionEntity(title, sellerId, startingPriceCents, minIncrementCents, endsAt))
        log.info("Auction {} created by {}", saved.id, sellerId)
        return saved
    }

    // The transaction exists only while this method runs:
    //   method starts   -> transaction opens, connection borrowed
    //   query runs      -> auction + bids loaded (join fetch)
    //   method returns  -> transaction closes, connection given back
    // The caller (AuctionGrpcService) then reads auction.bids in toProto(), AFTER the close.
    // That only works because findWithBidsById loaded the bids while the transaction was open.
    // readOnly = true: tells Hibernate and Postgres nothing will be written, so they skip some work.
    @Transactional(readOnly = true)
    fun get(auctionId: Long): AuctionEntity =
        auctions.findWithBidsById(auctionId) ?: throw AuctionNotFoundException(auctionId)

    // Open auctions that have not ended yet, with their bids loaded (one query, see the repository).
    // "Not ended" is checked here too, because an auction stays OPEN until the closing job (milestone 6)
    // marks it CLOSED, and that can be a few seconds after ends_at.
    @Transactional(readOnly = true)
    fun listActive(): List<AuctionEntity> =
        auctions.findActiveWithBids(AuctionStatus.OPEN, clock.instant())

}