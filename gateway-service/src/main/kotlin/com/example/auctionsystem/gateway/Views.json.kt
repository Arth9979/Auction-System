package com.example.auctionsystem.gateway

import com.example.auctionsystem.proto.auction.v1.Auction
import com.example.auctionsystem.proto.auction.v1.AuctionClosed
import com.example.auctionsystem.proto.auction.v1.Bid
import com.example.auctionsystem.proto.auction.v1.PlaceBidResponse
import com.example.auctionsystem.proto.wallet.v1.Wallet
import com.google.protobuf.Timestamp
import java.time.Instant

// ---- request bodies (JSON in) ----
// No user id in the bodies: identity comes from the Xx`-User-Id header.

data class DepositBody(val amountCents: Long)

data class NewAuctionBody(
    val title: String,
    val startingPriceCents: Long,
    val minIncrementCents: Long,
    val endsAt: Instant,             // ISO-8601 in JSON, e.g. "2030-01-01T12:00:00Z"
)

data class NewBidBody(val amountCents: Long)

// ---- responses (JSON out) ----

data class WalletView(val userId: String, val balanceCents: Long, val heldCents: Long, val availableCents: Long)

data class BidView(val id: Long, val auctionId: Long, val bidderId: String, val amountCents: Long, val placedAt: Instant)

data class AuctionView(
    val id: Long,
    val title: String,
    val sellerId: String,
    val startingPriceCents: Long,
    val minIncrementCents: Long,
    val endsAt: Instant,
    val status: String,              // "OPEN" / "CLOSED", without the proto enum prefix
    val currentPriceCents: Long,
    val currentWinnerId: String?,    // null until the first bid (proto: optional + hasCurrentWinnerId())
    val bids: List<BidView>,
)

data class PlacedBidView(val bid: BidView, val auction: AuctionView)

data class ClosedView(val winnerId: String?, val finalPriceCents: Long)   // used from milestone 6

// ---- proto -> view ----

fun Wallet.toView() = WalletView(userId, balanceCents, heldCents, availableCents)

fun Bid.toView() = BidView(id, auctionId, bidderId, amountCents, placedAt.toInstant())

fun Auction.toView() = AuctionView(
    id = id,
    title = title,
    sellerId = sellerId,
    startingPriceCents = startingPriceCents,
    minIncrementCents = minIncrementCents,
    endsAt = endsAt.toInstant(),
    status = status.name.removePrefix("AUCTION_STATUS_"),
    currentPriceCents = currentPriceCents,
    currentWinnerId = if (hasCurrentWinnerId()) currentWinnerId else null,
    bids = bidsList.map { it.toView() },
)

fun PlaceBidResponse.toView() = PlacedBidView(bid.toView(), auction.toView())

fun AuctionClosed.toView() = ClosedView(if (hasWinnerId()) winnerId else null, finalPriceCents)

fun Timestamp.toInstant(): Instant = Instant.ofEpochSecond(seconds, nanos.toLong())

fun Instant.toTimestamp(): Timestamp =
    Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()
