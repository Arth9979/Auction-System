package com.example.auctionsystem.gateway

import com.example.auctionsystem.proto.auction.v1.Auction
import com.example.auctionsystem.proto.auction.v1.AuctionEvent
import com.example.auctionsystem.proto.auction.v1.AuctionServiceGrpcKt
import com.example.auctionsystem.proto.auction.v1.AuctionStatus
import com.example.auctionsystem.proto.auction.v1.CreateAuctionRequest
import com.example.auctionsystem.proto.auction.v1.GetAuctionRequest
import com.example.auctionsystem.proto.auction.v1.PlaceBidRequest
import com.example.auctionsystem.proto.auction.v1.PlaceBidResponse
import com.example.auctionsystem.proto.auction.v1.WatchAuctionRequest
import com.example.auctionsystem.proto.auction.v1.auction
import com.example.auctionsystem.proto.auction.v1.auctionEvent
import com.example.auctionsystem.proto.auction.v1.bid
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Instant
import java.util.concurrent.CountDownLatch

// Stands in for auction-service: canned answers, and it records what the gateway sent.
class FakeAuctionService : AuctionServiceGrpcKt.AuctionServiceCoroutineImplBase() {

    @Volatile var lastCreate: CreateAuctionRequest? = null
    @Volatile var watchCancelled = CountDownLatch(1)

    override suspend fun createAuction(request: CreateAuctionRequest): Auction {
        lastCreate = request
        return sampleAuction(sellerId = request.sellerId, title = request.title)
    }

    override suspend fun getAuction(request: GetAuctionRequest): Auction {
        if (request.auctionId != AUCTION_ID) {
            throw StatusException(Status.NOT_FOUND.withDescription("auction ${request.auctionId} not found"))
        }
        return sampleAuction()
    }

    override suspend fun placeBid(request: PlaceBidRequest): PlaceBidResponse =
        throw StatusException(Status.FAILED_PRECONDITION.withDescription("insufficient funds: available 100, needed ${request.amountCents}"))

    // Snapshot, one bid, then stay open (like the real stream) until the caller goes away.
    override fun watchAuction(request: WatchAuctionRequest): Flow<AuctionEvent> = flow {
        emit(auctionEvent { auctionId = AUCTION_ID; snapshot = sampleAuction() })
        emit(
            auctionEvent {
                auctionId = AUCTION_ID
                bidPlaced = bid {
                    id = 1
                    auctionId = AUCTION_ID
                    bidderId = "bob"
                    amountCents = 600
                    placedAt = Instant.parse("2030-01-01T10:00:00Z").toTimestamp()
                }
            },
        )
        try {
            awaitCancellation()            // suspend until the gRPC call is cancelled
        } finally {
            watchCancelled.countDown()     // proves the cancellation reached the backend
        }
    }

    private fun sampleAuction(sellerId: String = "alice", title: String = "Lamp") = auction {
        id = AUCTION_ID
        this.title = title
        this.sellerId = sellerId
        startingPriceCents = 500
        minIncrementCents = 100
        endsAt = Instant.parse("2030-01-01T12:00:00Z").toTimestamp()
        status = AuctionStatus.AUCTION_STATUS_OPEN
        currentPriceCents = 500
    }

    companion object {
        const val AUCTION_ID = 7L
    }
}