package com.example.auctionsystem.auction

import com.example.auctionsystem.proto.auction.v1.AuctionEvent
import com.example.auctionsystem.proto.auction.v1.watchAuctionRequest
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@SpringBootTest(properties = ["spring.grpc.server.port=0"])
@Testcontainers
@Import(FakeWalletConfig::class)
class WatchAuctionTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Autowired lateinit var grpcService: AuctionGrpcService
    @Autowired lateinit var auctionService: AuctionService
    @Autowired lateinit var bidService: BidService
    @Autowired lateinit var updates: AuctionUpdates

    private fun newAuction(): Long =
        auctionService.create("seller", "Camera", 100, 10, Instant.now().plus(Duration.ofHours(1))).id!!

    @Test
    fun `watcher gets a snapshot first, then only this auction's live bids`() = runBlocking {
        val auctionId = newAuction()
        val otherAuctionId = newAuction()
        bidService.placeBid(auctionId, "alice", 100)   // placed before watching: must be in the snapshot

        val received = mutableListOf<AuctionEvent>()
        val watcher = launch {
            grpcService.watchAuction(watchAuctionRequest { this.auctionId = auctionId }).take(4).toList(received)
        }
        // Wait until the stream has subscribed and sent its snapshot.
        withTimeout(5_000) { while (received.isEmpty()) delay(10) }

        withContext(Dispatchers.IO) {
            bidService.placeBid(otherAuctionId, "zoe", 500)   // other auction: must not appear
            bidService.placeBid(auctionId, "bob", 110)
            bidService.placeBid(auctionId, "carol", 120)
        }
        // A late, out-of-order copy of bob's bid (as if its publisher thread was slow): must be skipped.
        updates.publish(AuctionUpdate.BidPlaced(auctionId, bidId = -1, bidderId = "bob", amountCents = 110, placedAt = Instant.now()))
        withContext(Dispatchers.IO) { bidService.placeBid(auctionId, "dave", 130) }

        withTimeout(5_000) { watcher.join() }

        assertEquals(AuctionEvent.EventCase.SNAPSHOT, received[0].eventCase)
        assertEquals(listOf(100L), received[0].snapshot.bidsList.map { it.amountCents })
        assertEquals(
            listOf("bob" to 110L, "carol" to 120L, "dave" to 130L),
            received.drop(1).map { it.bidPlaced.bidderId to it.bidPlaced.amountCents },
        )
    }

    @Test
    fun `watching an unknown auction ends the stream with NOT_FOUND`() = runBlocking {
        val e = assertFailsWith<StatusException> {
            grpcService.watchAuction(watchAuctionRequest { auctionId = 999_999 }).first()
        }
        assertEquals(Status.Code.NOT_FOUND, e.status.code)
    }
}