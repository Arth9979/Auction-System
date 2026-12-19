package com.example.auctionsystem.auction

import com.example.auctionsystem.proto.auction.v1.AuctionEvent
import com.example.auctionsystem.proto.auction.v1.watchAuctionRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Closing auctions: who wins, who pays, what watchers see, and several closers at once.
// The background job is off in tests (src/test/resources/config/application.properties),
// so every test calls the closer itself, exactly when it wants.
@SpringBootTest(properties = ["spring.grpc.server.port=0", "auction.closer.batch-size=5"])
@Testcontainers
@Import(FakeWalletConfig::class)
class AuctionCloserTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Autowired lateinit var auctionService: AuctionService
    @Autowired lateinit var bidService: BidService
    @Autowired lateinit var closer: AuctionCloser
    @Autowired lateinit var auctions: AuctionRepository
    @Autowired lateinit var grpcService: AuctionGrpcService
    @Autowired lateinit var wallet: FakeWalletClient
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var transaction: TransactionTemplate

    @AfterEach
    fun walletBackUp() { wallet.unavailable = false }

    private fun newAuction(): Long =
        auctionService.create("seller", "Camera", 100, 10, Instant.now().plus(Duration.ofHours(1))).id!!

    // Instead of waiting an hour: move the end time into the past, directly in the database.
    private fun endNow(auctionId: Long) {
        jdbc.update("UPDATE auctions SET ends_at = now() - interval '1 second' WHERE id = ?", auctionId)
    }

    // Close everything that is due (several batches if needed), then settle.
    private fun closeAll() {
        while (closer.closeDue().isNotEmpty()) { /* next batch */ }
        closer.settlePending()
    }

    @Test
    fun `the leader wins and pays, everyone else gets their money back`() {
        val auctionId = newAuction()
        bidService.placeBid(auctionId, "alice", 100)
        val winning = bidService.placeBid(auctionId, "bob", 150)
        endNow(auctionId)

        closeAll()

        val auction = auctions.findById(auctionId).orElseThrow()
        assertEquals(AuctionStatus.CLOSED, auction.status)
        assertEquals("bob", auction.currentWinnerId)
        assertNotNull(auction.settledAt)
        assertEquals(setOf(winning.bid.holdId), wallet.capturedFor(auctionId).keys, "bob's hold was captured")
        assertTrue(wallet.heldFor(auctionId).isEmpty(), "no money stays held for this auction")
    }

    @Test
    fun `an auction nobody bid on closes and is settled without a payment`() {
        val auctionId = newAuction()
        endNow(auctionId)

        closeAll()

        val auction = auctions.findById(auctionId).orElseThrow()
        assertEquals(AuctionStatus.CLOSED, auction.status)
        assertNull(auction.currentWinnerId)
        assertNotNull(auction.settledAt)
        assertTrue(wallet.capturedFor(auctionId).isEmpty())
    }

    @Test
    fun `a bid after the end time is rejected, even before the closer has run`() {
        val auctionId = newAuction()
        endNow(auctionId)

        assertFailsWith<BidRejectedException> { bidService.placeBid(auctionId, "alice", 100) }
        assertTrue(wallet.heldFor(auctionId).isEmpty())
    }

    @Test
    fun `a failed capture is retried on the next run`() {
        val auctionId = newAuction()
        bidService.placeBid(auctionId, "alice", 100)
        endNow(auctionId)

        wallet.unavailable = true
        closeAll()
        val pending = auctions.findById(auctionId).orElseThrow()
        assertEquals(AuctionStatus.CLOSED, pending.status, "closing does not depend on the wallet")
        assertNull(pending.settledAt, "not paid yet")

        wallet.unavailable = false
        closer.settlePending()
        assertNotNull(auctions.findById(auctionId).orElseThrow().settledAt)
        assertEquals(1, wallet.capturedFor(auctionId).size)
    }

    @Test
    fun `watchers get the result and their stream ends`() = runBlocking {
        val auctionId = newAuction()
        bidService.placeBid(auctionId, "alice", 100)

        val received = mutableListOf<AuctionEvent>()
        // No take(n) here: the stream has to end by itself.
        val watcher = launch { grpcService.watchAuction(watchAuctionRequest { this.auctionId = auctionId }).toList(received) }
        withTimeout(5_000) { while (received.isEmpty()) delay(10) }

        withContext(Dispatchers.IO) {
            endNow(auctionId)
            closeAll()
        }
        withTimeout(5_000) { watcher.join() }

        assertEquals(listOf(AuctionEvent.EventCase.SNAPSHOT, AuctionEvent.EventCase.AUCTION_CLOSED), received.map { it.eventCase })
        assertEquals("alice", received[1].auctionClosed.winnerId)
        assertEquals(100L, received[1].auctionClosed.finalPriceCents)
    }

    @Test
    fun `watching an auction that already ended gives the snapshot and the result, then ends`() = runBlocking {
        val auctionId = newAuction()
        withContext(Dispatchers.IO) {
            endNow(auctionId)
            closeAll()
        }

        val received = withTimeout(5_000) {
            grpcService.watchAuction(watchAuctionRequest { this.auctionId = auctionId }).toList()
        }

        assertEquals(listOf(AuctionEvent.EventCase.SNAPSHOT, AuctionEvent.EventCase.AUCTION_CLOSED), received.map { it.eventCase })
        assertTrue(!received[1].auctionClosed.hasWinnerId(), "nobody bid")
    }

    @Test
    fun `a closer skips an auction another closer is working on, instead of waiting for it`() {
        closeAll()   // start from no due auctions
        val busy = newAuction()
        val free = newAuction()
        endNow(busy)
        endNow(free)

        // Play "another closer": lock the busy auction's row in a transaction that stays open.
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val otherCloser = Executors.newSingleThreadExecutor()
        val holding = otherCloser.submit {
            transaction.execute {
                jdbc.queryForObject("SELECT id FROM auctions WHERE id = ? FOR UPDATE", Long::class.java, busy)
                locked.countDown()
                release.await()
            }
        }
        locked.await()

        // Our closer must not wait for that lock: it closes what it can and returns.
        val closer2 = Executors.newSingleThreadExecutor()
        val closedNow = closer2.submit<List<Long>> { closer.closeDue().map { it.auctionId } }.get(5, TimeUnit.SECONDS)
        assertEquals(listOf(free), closedNow)

        // The other side finishes (here: without closing it). The next run picks the busy one up.
        release.countDown()
        holding.get(5, TimeUnit.SECONDS)
        assertEquals(listOf(busy), closer.closeDue().map { it.auctionId })
        otherCloser.shutdown()
        closer2.shutdown()
    }

    @Test
    fun `several closers at once split the work and close every auction exactly once`() {
        closeAll()   // other tests may have left due auctions behind: start from none
        // 20 due auctions, 4 closers starting together, each taking at most 5 (batch-size=5 above).
        val due = (1..20).map { newAuction().also { id -> bidService.placeBid(id, "alice", 100) } }
        due.forEach { endNow(it) }

        val closedIds = Collections.synchronizedList(mutableListOf<Long>())
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val ready = CountDownLatch(4)
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        repeat(4) {
            pool.submit {
                ready.countDown()
                go.await()
                try {
                    closedIds += closer.closeDue().map { it.auctionId }
                } catch (e: Throwable) {
                    errors += e
                }
            }
        }
        ready.await()
        go.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))

        assertEquals(emptyList(), errors.map { it.toString() }, "no closer failed")
        assertEquals(due.sorted(), closedIds.sorted(), "in ONE round, every auction was closed by exactly one closer")
    }
}