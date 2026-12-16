package com.example.auctionsystem.auction

import com.example.auctionsystem.proto.auction.v1.Auction
import com.example.auctionsystem.proto.auction.v1.AuctionServiceGrpcKt
import com.example.auctionsystem.proto.auction.v1.CreateAuctionRequest
import com.example.auctionsystem.proto.auction.v1.GetAuctionRequest
import com.example.auctionsystem.proto.auction.v1.PlaceBidRequest
import com.example.auctionsystem.proto.auction.v1.PlaceBidResponse
import com.example.auctionsystem.proto.auction.v1.placeBidResponse
import com.example.auctionsystem.proto.auction.v1.ListActiveAuctionsRequest
import com.example.auctionsystem.proto.auction.v1.ListActiveAuctionsResponse
import com.example.auctionsystem.proto.auction.v1.listActiveAuctionsResponse
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import java.time.Clock

// The gRPC adapter: checks the shape of requests, calls the services, converts results and errors.
//  // WatchAuction is not overridden yet, so it answers UNIMPLEMENTED.
@Service
class AuctionGrpcService(
    private val auctionService: AuctionService,
    private val bidService: BidService,
    private val clock: Clock,
) : AuctionServiceGrpcKt.AuctionServiceCoroutineImplBase() {

    override suspend fun createAuction(request: CreateAuctionRequest): Auction {
        val sellerId = request.sellerId.trim()
        val title = request.title.trim()
        if (sellerId.isEmpty()) throw invalid("seller_id must not be empty")
        if (title.isEmpty()) throw invalid("title must not be empty")
        if (request.startingPriceCents <= 0) throw invalid("starting_price_cents must be positive")
        if (request.minIncrementCents <= 0) throw invalid("min_increment_cents must be positive")
        if (!request.hasEndsAt()) throw invalid("ends_at is required")
        val endsAt = request.endsAt.toInstant()
        if (!endsAt.isAfter(clock.instant())) throw invalid("ends_at must be in the future")

        return call {
            auctionService.create(sellerId, title, request.startingPriceCents, request.minIncrementCents, endsAt)
                .toProto()
        }
    }

    override suspend fun getAuction(request: GetAuctionRequest): Auction =
        call { auctionService.get(request.auctionId).toProto(includeBids = true) }

    override suspend fun placeBid(request: PlaceBidRequest): PlaceBidResponse {
        val bidderId = request.bidderId.trim()
        if (bidderId.isEmpty()) throw invalid("bidder_id must not be empty")
        if (request.amountCents <= 0) throw invalid("amount_cents must be positive")

        val placed = call { bidService.placeBid(request.auctionId, bidderId, request.amountCents) }
        return placeBidResponse {
            bid = placed.bid.toProto()
            auction = placed.auction.toProto()
        }
    }
    override suspend fun listActiveAuctions(request: ListActiveAuctionsRequest): ListActiveAuctionsResponse =
        call {
            val active = auctionService.listActive()
            listActiveAuctionsResponse {
                auctions += active.map { it.toProto(includeBids = true) }
            }
        }

    // Runs blocking database work off the gRPC threads and turns business errors into status codes.
    private suspend fun <T> call(block: () -> T): T =
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: AuctionException) {
            throw e.toStatusException()
        }

    private fun AuctionException.toStatusException(): StatusException {
        val status = when (this) {
            is AuctionNotFoundException -> Status.NOT_FOUND
            is BidRejectedException -> Status.FAILED_PRECONDITION
            is ConcurrentBidException -> Status.ABORTED
            is ConcurrentBidException -> Status.ABORTED
            is WalletUnavailableException -> Status.UNAVAILABLE
        }
        return StatusException(status.withDescription(message))
    }

    private fun invalid(description: String) =
        StatusException(Status.INVALID_ARGUMENT.withDescription(description))
}