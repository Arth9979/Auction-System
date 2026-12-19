package com.example.auctionsystem.auction

import com.example.auctionsystem.proto.auction.v1.AuctionEvent
import com.example.auctionsystem.proto.auction.v1.WatchAuctionRequest
import com.example.auctionsystem.proto.auction.v1.auctionEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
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
import kotlinx.coroutines.flow.transformWhile
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import java.time.Clock

// The gRPC adapter: checks the shape of requests, calls the services, converts results and errors.
@Service
class AuctionGrpcService(
    private val auctionService: AuctionService,
    private val bidService: BidService,
    private val clock: Clock,
    private val updates: AuctionUpdates,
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

    // Server streaming: one request, then a stream of events until the auction closes or the client disconnects.
    // Not suspend: it returns a cold Flow, which grpc-kotlin collects and sends message by message.
    override fun watchAuction(request: WatchAuctionRequest): Flow<AuctionEvent> {
        val auctionId = request.auctionId
        return flow {
            // Bids for one auction only ever go up, so a bid not higher than the last one we sent
            // is a duplicate (already in the snapshot) or arrived out of order: skip it.
            var highestSentCents = -1L

            updates.flow
                .onSubscription {
                    // Runs once we are already subscribed: any bid committed from now on is caught by
                    // the subscription, so loading the snapshot here cannot miss one.
                    val auction = withContext(Dispatchers.IO) { auctionService.get(auctionId) }
                    emit(AuctionUpdate.Snapshot(auction))
                }
                .filter { it.auctionId == auctionId }
                // Like collect, but the lambda returns whether to go on: false ends the stream (and the
                // gRPC call, with status OK) right after the closed event has been sent.
                .transformWhile { update ->
                    when (update) {
                        is AuctionUpdate.Snapshot -> {
                            highestSentCents = update.auction.bids.maxOfOrNull { it.amountCents } ?: -1L
                            emit(auctionEvent { this.auctionId = auctionId; snapshot = update.auction.toProto(includeBids = true) })
                            // Watching an auction that has already ended: send the result too, and stop.
                            if (update.auction.status == AuctionStatus.CLOSED) {
                                emit(auctionEvent { this.auctionId = auctionId; auctionClosed = AuctionUpdate.Closed.of(update.auction).toProto() })
                                false
                            } else {
                                true
                            }
                        }
                        is AuctionUpdate.BidPlaced -> {
                            if (update.amountCents > highestSentCents) {
                                highestSentCents = update.amountCents
                                emit(auctionEvent { this.auctionId = auctionId; bidPlaced = update.toProto() })
                            }
                            true
                        }
                        is AuctionUpdate.Closed -> {
                            emit(auctionEvent { this.auctionId = auctionId; auctionClosed = update.toProto() })
                            false
                        }
                    }
                }
                .collect { emit(it) }
        }.catch { e ->
            // e.g. AuctionNotFoundException from the snapshot: end the stream with a proper status code.
            throw if (e is AuctionException) e.toStatusException() else e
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
            is WalletUnavailableException -> Status.UNAVAILABLE
        }
        return StatusException(status.withDescription(message))
    }

    private fun invalid(description: String) =
        StatusException(Status.INVALID_ARGUMENT.withDescription(description))
}