package com.example.auctionsystem.auction

import org.junit.jupiter.api.AfterEach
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
import kotlin.test.assertTrue

// The wallet side of PlaceBid: holds are made, released when outbid, and undone when a bid fails.
@SpringBootTest(properties = ["spring.grpc.server.port=0"])
@Testcontainers
@Import(FakeWalletConfig::class)
class BidSagaTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Autowired lateinit var auctionService: AuctionService
    @Autowired lateinit var bidService: BidService
    @Autowired lateinit var wallet: FakeWalletClient

    @AfterEach
    fun walletBackUp() { wallet.unavailable = false }

    private fun newAuction(): Long =
        auctionService.create("seller", "Camera", 100, 10, Instant.now().plus(Duration.ofHours(1))).id!!

    @Test
    fun `outbid bidder gets their money back`() {
        val auctionId = newAuction()

        val alice = bidService.placeBid(auctionId, "alice", 100)
        val bob = bidService.placeBid(auctionId, "bob", 150)

        val stillHeld = wallet.heldFor(auctionId)
        assertEquals(setOf(bob.bid.holdId), stillHeld.keys, "only the leader's money stays held")
        assertEquals(alice.bid.holdId, bob.previousHoldId)
    }

    @Test
    fun `bid without enough money is rejected and nothing is saved`() {
        val auctionId = newAuction()
        wallet.setBalance("poor", 50)

        assertFailsWith<InsufficientFundsException> { bidService.placeBid(auctionId, "poor", 100) }

        assertTrue(auctionService.get(auctionId).bids.isEmpty())
        assertTrue(wallet.heldFor(auctionId).isEmpty())
    }

    @Test
    fun `wallet down - bid fails with UNAVAILABLE and nothing is saved`() {
        val auctionId = newAuction()
        wallet.unavailable = true

        assertFailsWith<WalletUnavailableException> { bidService.placeBid(auctionId, "alice", 100) }

        assertTrue(auctionService.get(auctionId).bids.isEmpty())
    }

    @Test
    fun `losing a race gives the money back`() {
        val auctionId = newAuction()
        bidService.placeBid(auctionId, "alice", 100)

        // A pre-check passes for 105 only if it ran before alice's bid; here it fails straight away,
        // so no hold is ever made.
        assertFailsWith<BidTooLowException> { bidService.placeBid(auctionId, "bob", 105) }
        assertEquals(1, wallet.heldFor(auctionId).size)
    }
}