
package com.example.auctionsystem.gateway

import com.example.auctionsystem.proto.auction.v1.AuctionEvent
import com.example.auctionsystem.proto.auction.v1.createAuctionRequest
import com.example.auctionsystem.proto.auction.v1.getAuctionRequest
import com.example.auctionsystem.proto.auction.v1.listActiveAuctionsRequest
import com.example.auctionsystem.proto.auction.v1.placeBidRequest
import com.example.auctionsystem.proto.auction.v1.watchAuctionRequest
import io.grpc.StatusException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.time.Duration

@RestController
@RequestMapping("/auctions")
class AuctionController(
    private val grpc: GrpcClients,
    @Value("\${gateway.heartbeat}") private val heartbeat: Duration,
) {

    // POST /auctions  (X-User-Id = seller)  -> 201 Created, Location: /auctions/{id}
    @PostMapping
    fun create(
        @RequestHeader(USER_HEADER) userId: String,     // missing header -> 400 automatically
        @RequestBody body: NewAuctionBody,
    ): ResponseEntity<AuctionView> {
        val auction = grpc.auctions().createAuction(
            createAuctionRequest {
                sellerId = userId
                title = body.title
                startingPriceCents = body.startingPriceCents
                minIncrementCents = body.minIncrementCents
                endsAt = body.endsAt.toTimestamp()
            },
        )
        return ResponseEntity.created(URI.create("/auctions/${auction.id}")).body(auction.toView())
    }

    // GET /auctions  -> open auctions, each with its bids
    @GetMapping
    fun listActive(): List<AuctionView> =
        grpc.auctions().listActiveAuctions(listActiveAuctionsRequest {}).auctionsList.map { it.toView() }

    // GET /auctions/{id}
    @GetMapping("/{id}")
    fun get(@PathVariable id: Long): AuctionView =
        grpc.auctions().getAuction(getAuctionRequest { auctionId = id }).toView()

    // POST /auctions/{id}/bids  (X-User-Id = bidder)  -> 201 with the bid and the auction after it
    @PostMapping("/{id}/bids")
    fun placeBid(
        @PathVariable id: Long,
        @RequestHeader(USER_HEADER) userId: String,
        @RequestBody body: NewBidBody,
    ): ResponseEntity<PlacedBidView> {
        val placed = grpc.auctions().placeBid(
            placeBidRequest {
                auctionId = id
                bidderId = userId
                amountCents = body.amountCents
            },
        )
        return ResponseEntity.status(201).body(placed.toView())
    }

    // GET /auctions/{id}/stream  -> Server-Sent Events: snapshot first, then one event per bid.
    @GetMapping("/{id}/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun stream(@PathVariable id: Long): Flow<ServerSentEvent<Any>> {
        // Once the stream starts, the HTTP status (200) is already sent and can't change.
        // So check that the auction exists first: an unknown id becomes a normal 404.
        grpc.auctions().getAuction(getAuctionRequest { auctionId = id })

        // Cold flow: the gRPC call starts only when Spring starts collecting.
        val events = grpc.auctionWatcher
            .watchAuction(watchAuctionRequest { auctionId = id })
            .map { it.toSse() }

        // channelFlow: two coroutines (heartbeat + events) feed one output.
        return channelFlow {
            // A write every few seconds: it keeps proxies from closing an idle connection, and it is how
            // we notice that the client has gone (the write fails), which cancels everything below.
            val beats = launch {
                while (true) {
                    delay(heartbeat.toMillis())
                    send(ServerSentEvent.builder<Any>().comment("keep-alive").build())
                }
            }
            events.collect { send(it) }
            beats.cancel()   // the backend ended the stream (milestone 6: auction closed): end the response
        }.catch { e ->
            // A gRPC error after the stream started: too late for an HTTP status, so send it as an event.
            if (e !is StatusException) throw e
            emit(
                ServerSentEvent.builder<Any>(mapOf("grpcStatus" to e.status.code.name, "detail" to e.status.description))
                    .event("problem")
                    .build(),
            )
        }
    }

    private fun AuctionEvent.toSse(): ServerSentEvent<Any> = when (eventCase) {
        AuctionEvent.EventCase.SNAPSHOT -> sse("snapshot", snapshot.toView())
        AuctionEvent.EventCase.BID_PLACED -> sse("bid", bidPlaced.toView(), id = bidPlaced.id.toString())
        AuctionEvent.EventCase.AUCTION_CLOSED -> sse("closed", auctionClosed.toView())
        AuctionEvent.EventCase.EVENT_NOT_SET, null -> ServerSentEvent.builder<Any>().comment("unknown event").build()
    }

    private fun sse(name: String, data: Any, id: String? = null): ServerSentEvent<Any> =
        ServerSentEvent.builder(data).event(name).apply { if (id != null) id(id) }.build()

    companion object {
        const val USER_HEADER = "X-User-Id"
    }
}