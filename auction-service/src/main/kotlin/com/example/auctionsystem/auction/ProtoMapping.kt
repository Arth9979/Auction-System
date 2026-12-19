package com.example.auctionsystem.auction

import com.example.auctionsystem.proto.auction.v1.Auction
import com.example.auctionsystem.proto.auction.v1.Bid
import com.example.auctionsystem.proto.auction.v1.auction
import com.example.auctionsystem.proto.auction.v1.bid
import com.google.protobuf.Timestamp
import com.example.auctionsystem.proto.auction.v1.AuctionClosed
import com.example.auctionsystem.proto.auction.v1.auctionClosed
import java.time.Instant
import com.example.auctionsystem.proto.auction.v1.AuctionStatus as ProtoAuctionStatus

// Converts database entities into protobuf messages. Only the gRPC layer calls these.

fun AuctionEntity.toProto(includeBids: Boolean = false): Auction {
    val entity = this
    return auction {
        id = checkNotNull(entity.id) { "auction has not been saved yet" }
        title = entity.title
        sellerId = entity.sellerId
        startingPriceCents = entity.startingPriceCents
        minIncrementCents = entity.minIncrementCents
        endsAt = entity.endsAt.toTimestamp()
        status = when (entity.status) {
            AuctionStatus.OPEN -> ProtoAuctionStatus.AUCTION_STATUS_OPEN
            AuctionStatus.CLOSED -> ProtoAuctionStatus.AUCTION_STATUS_CLOSED
        }
        currentPriceCents = entity.currentPriceCents
        entity.currentWinnerId?.let { currentWinnerId = it }
        // Only touch the lazy bids collection when the caller loaded it.
        if (includeBids) bids += entity.bids.map { it.toProto() }
    }
}

fun BidEntity.toProto(): Bid {
    val entity = this
    return bid {
        id = checkNotNull(entity.id) { "bid has not been saved yet" }
        auctionId = checkNotNull(entity.auction.id)
        bidderId = entity.bidderId
        amountCents = entity.amountCents
        placedAt = entity.placedAt.toTimestamp()
    }
}

fun AuctionUpdate.BidPlaced.toProto(): Bid {
    val update = this
    return bid {
        id = update.bidId
        auctionId = update.auctionId
        bidderId = update.bidderId
        amountCents = update.amountCents
        placedAt = update.placedAt.toTimestamp()
    }
}

fun AuctionUpdate.Closed.toProto(): AuctionClosed {
    val update = this
    return auctionClosed {
        update.winnerId?.let { winnerId = it }   // optional field: left unset when nobody bid
        finalPriceCents = update.finalPriceCents
    }
}

fun Instant.toTimestamp(): Timestamp =
    Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()

fun Timestamp.toInstant(): Instant = Instant.ofEpochSecond(seconds, nanos.toLong())