package com.example.auctionsystem.auction

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

// One row of the "bids" table. Bids are never changed after they are written.
@Entity
@Table(name = "bids")
class BidEntity(
    // The link to the auction. This side OWNS the relationship: it is the only side with a column.
    //
    // How Hibernate knows the tables are connected (it never reads the foreign key from Postgres):
    //   - the field's type is AuctionEntity        -> it points to the "auctions" table
    //   - @JoinColumn(name = "auction_id")         -> the pointer is stored in bids.auction_id
    //   - it points to AuctionEntity's @Id         -> auctions.id
    // Saving a bid writes auction_id = auction.id. Reading bid.auction runs SELECT ... WHERE id = auction_id.
    //
    // @ManyToOne: many bids -> one auction.
    // LAZY: don't load the auction until bid.auction is used. @ManyToOne is EAGER by default (a JPA
    //   design mistake): every loaded bid would also load its auction, wanted or not.
    // optional = false: every bid must have an auction.
    //
    // The database enforces the same link separately, with "REFERENCES auctions (id)" in the migration.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "auction_id")
    var auction: AuctionEntity,

    @Column(nullable = false)
    var bidderId: String,

    @Column(nullable = false)
    var amountCents: Long,

    // unique = true: one wallet hold can never back two bids (UNIQUE in the migration too).
    @Column(nullable = false, unique = true)
    var holdId: UUID,

    @Column(nullable = false)
    var placedAt: Instant,
) {
    // Primary key, created by Postgres on insert; null until saved.
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
}
