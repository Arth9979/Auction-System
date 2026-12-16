package com.example.auctionsystem.auction
import org.springframework.context.annotation.Import
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// Runs the real service against a real Postgres 18 started in Docker for this test class.
@SpringBootTest(properties = ["spring.grpc.server.port=0"])
@Testcontainers
@Import(FakeWalletConfig::class)
class BidConcurrencyTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Autowired lateinit var auctionService: AuctionService
    @Autowired lateinit var bidService: BidService
    @Autowired lateinit var wallet: FakeWalletClient

    private fun newAuction(startCents: Long = 100, incrementCents: Long = 10): Long =
        auctionService.create(
            sellerId = "seller",
            title = "Camera",
            startingPriceCents = startCents,
            minIncrementCents = incrementCents,
            endsAt = Instant.now().plus(Duration.ofHours(1)),
        ).id!!

    @Test
    fun `twenty bidders with the same amount - exactly one wins`() {
        val auctionId = newAuction()

        val results = runAtTheSameTime(20) { i -> bidService.placeBid(auctionId, "bidder-$i", 500) }

        val winners = results.filter { it.isSuccess }.map { it.getOrThrow() }
        val failures = results.mapNotNull { it.exceptionOrNull() }
        println("same amount: ${winners.size} won, " +
                "${failures.count { it is ConcurrentBidException }} ABORTED, " +
                "${failures.count { it is BidRejectedException }} FAILED_PRECONDITION")

        assertEquals(1, winners.size, "exactly one bid must win")
        // Every loser gets a clean business error, never a raw database exception.
        assertTrue(failures.all { it is ConcurrentBidException || it is BidRejectedException }, "$failures")

        val auction = auctionService.get(auctionId)
        assertEquals(1, auction.bids.size, "only the winning bid is stored")
        assertEquals(winners.single().bid.bidderId, auction.currentWinnerId)
        assertEquals(500, auction.currentPriceCents)
        assertEquals(1, auction.version, "the auction row was updated exactly once")
        assertEquals(setOf(auction.currentHoldId), wallet.heldFor(auctionId).keys)
    }

    @Test
    fun `twenty bidders with different amounts - no update is lost`() {
        val auctionId = newAuction(startCents = 100, incrementCents = 10)

        // Amounts 100, 110, ..., 290: all valid on an empty auction, so they really compete.
        val results = runAtTheSameTime(20) { i -> bidService.placeBid(auctionId, "bidder-$i", 100L + i * 10) }

        val accepted = results.filter { it.isSuccess }.map { it.getOrThrow().bid }
        val failures = results.mapNotNull { it.exceptionOrNull() }
        println("different amounts: ${accepted.size} accepted, ${failures.size} rejected")

        assertTrue(accepted.isNotEmpty())
        assertTrue(failures.all { it is ConcurrentBidException || it is BidRejectedException }, "$failures")

        val auction = auctionService.get(auctionId)
        val highest = accepted.maxBy { it.amountCents }
        // The auction agrees with the bids table: nothing was overwritten by a stale write.
        assertEquals(accepted.size, auction.bids.size)
        assertEquals(highest.amountCents, auction.currentPriceCents)
        assertEquals(highest.bidderId, auction.currentWinnerId)
        assertEquals(accepted.size.toLong(), auction.version)
        assertEquals(setOf(auction.currentHoldId), wallet.heldFor(auctionId).keys)
        assertEquals(auction.currentPriceCents, wallet.heldFor(auctionId).values.single().amountCents)
        // In the order they were saved, each accepted bid beat the previous one by at least the increment.
        val amountsInOrder = auction.bids.sortedBy { it.id }.map { it.amountCents }
        amountsInOrder.zipWithNext().forEach { (before, after) -> assertTrue(after >= before + 10, "$amountsInOrder") }
    }

    @Test
    fun `rules are enforced`() {
        val auctionId = newAuction(startCents = 100, incrementCents = 10)

        assertFailsWith<BidTooLowException> { bidService.placeBid(auctionId, "alice", 99) }
        assertFailsWith<BidRejectedException> { bidService.placeBid(auctionId, "seller", 200) }
        bidService.placeBid(auctionId, "alice", 100)                  // first bid may equal the start
        assertFailsWith<BidTooLowException> { bidService.placeBid(auctionId, "bob", 105) }  // needs 110
        bidService.placeBid(auctionId, "bob", 110)
        assertFailsWith<AuctionNotFoundException> { bidService.placeBid(999_999, "bob", 500) }
    }

    // Starts n tasks on n threads and releases them all at the same instant.
    private fun <T> runAtTheSameTime(n: Int, task: (Int) -> T): List<Result<T>> {
        val pool = Executors.newFixedThreadPool(n)
        val ready = CountDownLatch(n)
        val go = CountDownLatch(1)
        try {
            val futures = (0 until n).map { i ->
                pool.submit<Result<T>> {
                    ready.countDown()
                    go.await()
                    runCatching { task(i) }
                }
            }
            ready.await()
            go.countDown()
            return futures.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }
}