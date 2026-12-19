package com.example.auctionsystem.auction

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.OneToMany
import jakarta.persistence.OrderBy
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant
import java.util.UUID

enum class AuctionStatus { OPEN, CLOSED }

// One row of the "auctions" table. The bidding rules live here, next to the data they protect.
// @Entity: Hibernate loads and saves objects of this class as table rows.
// @Table: the table it maps to. Column names come from field names: sellerId -> seller_id.
@Entity
@Table(name = "auctions")
class AuctionEntity(
    // nullable = false: this column must never be NULL (the migration says NOT NULL too).
    @Column(nullable = false)
    var title: String,

    @Column(nullable = false)
    var sellerId: String,

    @Column(nullable = false)
    var startingPriceCents: Long,

    @Column(nullable = false)
    var minIncrementCents: Long,

    @Column(nullable = false)
    var endsAt: Instant,
) {
    // @Id: the primary key.
    // IDENTITY: Postgres creates the id when the row is inserted, so it is null until the first save.
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null

    // STRING: stored as the text 'OPEN' / 'CLOSED'. The default (ORDINAL) would store 0 / 1,
    // and reordering the enum later would silently change the meaning of every existing row.
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: AuctionStatus = AuctionStatus.OPEN

    @Column(nullable = false)
    var currentPriceCents: Long = startingPriceCents

    var currentWinnerId: String? = null

    var currentHoldId: UUID? = null

    // When the winner's money was captured. Null while open, and while a closed auction's payment is pending.
    var settledAt: Instant? = null

    // Optimistic lock: every UPDATE becomes "... WHERE id = ? AND version = ?" and bumps the number.
    // If another transaction changed the row first, 0 rows match and Hibernate throws.
    @Version
    var version: Long = 0

    // The bids of this auction. Note: the auctions table has NO column for bids. A column holds one
    // value, and an auction has many bids, so the link lives on the "many" side: bids.auction_id.
    //
    // @OneToMany: one auction -> many bids.
    // mappedBy = "auction": "I have no column of my own. I am the reverse view of the `auction` field
    //   in BidEntity." Hibernate fills this list with: SELECT ... FROM bids WHERE auction_id = <this id>.
    //   Deleting this field would not change the database at all; you'd only lose auction.bids in Kotlin.
    //
    // LAZY (the default for @OneToMany): the bids are NOT loaded with the auction. The field holds a
    //   placeholder that runs that query the first time you read it, and that needs an open transaction.
    //   Reading it after the transaction has closed throws LazyInitializationException.
    //   See AuctionRepository.findWithBidsById for how GetAuction avoids that.
    //
    // @OrderBy: when the list is loaded, sort it highest bid first.
    @OneToMany(mappedBy = "auction")
    @OrderBy("amountCents DESC")
    var bids: MutableList<BidEntity> = mutableListOf()

    // The first bid may equal the starting price; every later bid must beat the current one by the increment.
    fun minimumNextBidCents(): Long =
        if (currentWinnerId == null) startingPriceCents else currentPriceCents + minIncrementCents

    // Throws if this bid is not allowed right now. Changes nothing.
    fun checkBid(bidderId: String, amountCents: Long, now: Instant) {
        if (status != AuctionStatus.OPEN || !now.isBefore(endsAt)) {
            throw BidRejectedException("auction $id is closed")
        }
        if (bidderId == sellerId) {
            throw BidRejectedException("the seller cannot bid on their own auction")
        }
        val minimum = minimumNextBidCents()
        if (amountCents < minimum) {
            throw BidTooLowException(amountCents, minimum)
        }
    }

    // Checks the rules again, then makes this bid the leading one.
    fun acceptBid(bidderId: String, amountCents: Long, holdId: UUID, now: Instant): BidEntity {
        checkBid(bidderId, amountCents, now)
        currentPriceCents = amountCents
        currentWinnerId = bidderId
        currentHoldId = holdId
        return BidEntity(this, bidderId, amountCents, holdId, now)
    }
    // Time is up: no more bids. The current leader (if any) has won; their hold is captured afterwards.
    fun close(now: Instant) {
        check(status == AuctionStatus.OPEN) { "auction $id is already closed" }
        status = AuctionStatus.CLOSED
        // Nobody bid: there is no money to take, so the auction is settled right away.
        if (currentHoldId == null) settledAt = now
    }
}