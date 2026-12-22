package com.example.auctionsystem.auction

//import kotlinx.coroutines.channels.BufferOverflow
//import kotlinx.coroutines.flow.MutableSharedFlow
//import kotlinx.coroutines.flow.SharedFlow
//import kotlinx.coroutines.flow.asSharedFlow
//import org.springframework.stereotype.Component
import java.time.Instant

// Something that changed on an auction, as seen by watchers.
sealed interface AuctionUpdate {
    val auctionId: Long

    // A bid was accepted (published by BidService after its transaction committed).
    data class BidPlaced(
        override val auctionId: Long,
        val bidId: Long,
        val bidderId: String,
        val amountCents: Long,
        val placedAt: Instant,
    ) : AuctionUpdate

    // The full current state. Never published: each WatchAuction stream creates its own,
    // to put it in front of the live updates (see AuctionGrpcService.watchAuction).
    data class Snapshot(val auction: AuctionEntity) : AuctionUpdate {
        override val auctionId: Long get() = checkNotNull(auction.id)
    }

    // The auction ended (published by AuctionCloser after its transaction committed). The last event of a stream.
    data class Closed(
        override val auctionId: Long,
        val winnerId: String?,          // null if nobody bid
        val finalPriceCents: Long,
    ) : AuctionUpdate {
        companion object {
            fun of(auction: AuctionEntity) =
                Closed(checkNotNull(auction.id), auction.currentWinnerId, auction.currentPriceCents)
        }
    }
}
//
//// Fans each update out to every connected watcher, like MessageBroadcaster in the chat app.
//// In memory: a watcher only sees bids placed through THIS process (milestone 8 fixes that for 2 replicas).
//@Component
//class AuctionUpdates {
//
//    // extraBufferCapacity: room for updates that watchers have not collected yet.
//    // DROP_OLDEST: when a watcher is so slow that the buffer is full, drop its oldest update
//    // instead of making the bidder wait. A bid must never be slowed down by someone's slow connection.
//    private val updates = MutableSharedFlow<AuctionUpdate>(
//        extraBufferCapacity = 1024,
//        onBufferOverflow = BufferOverflow.DROP_OLDEST,
//    )
//
//    val flow: SharedFlow<AuctionUpdate> = updates.asSharedFlow()
//
//    // Not suspend: BidService is blocking code. With DROP_OLDEST, tryEmit never fails and never waits.
//    fun publish(update: AuctionUpdate) {
//        updates.tryEmit(update)
//    }
//}