package com.example.auctionsystem.auction

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.UUID

// An in-memory wallet for auction-service tests, so they don't need a running wallet-service.
// It remembers every hold that is still HELD, so tests can check that compensation really happened.
class FakeWalletClient : WalletClient {

    data class Hold(val userId: String, val amountCents: Long, val auctionId: Long)

    private val held = mutableMapOf<UUID, Hold>()
    private val captured = mutableMapOf<UUID, Hold>()
    private val balances = mutableMapOf<String, Long>()

    // Set to true to simulate a wallet that does not answer.
    @Volatile var unavailable = false

    @Synchronized fun setBalance(userId: String, cents: Long) { balances[userId] = cents }

    // Holds still HELD for one auction.
    @Synchronized fun heldFor(auctionId: Long): Map<UUID, Hold> = held.filterValues { it.auctionId == auctionId }

    // Holds captured (paid) for one auction.
    @Synchronized fun capturedFor(auctionId: Long): Map<UUID, Hold> = captured.filterValues { it.auctionId == auctionId }

    @Synchronized
    override fun reserve(holdId: UUID, userId: String, amountCents: Long, auctionId: Long) {
        if (unavailable) throw WalletUnavailableException("fake wallet is down")
        if (holdId in held) return  // idempotent, like the real one
        val heldByUser = held.values.filter { it.userId == userId }.sumOf { it.amountCents }
        val available = balances.getOrDefault(userId, DEFAULT_BALANCE) - heldByUser
        if (amountCents > available) throw InsufficientFundsException("$userId has only $available available")
        held[holdId] = Hold(userId, amountCents, auctionId)
    }

    @Synchronized
    override fun release(holdId: UUID) {
        if (unavailable) throw WalletUnavailableException("fake wallet is down")
        held.remove(holdId)
    }

    @Synchronized
    override fun capture(holdId: UUID) {
        if (unavailable) throw WalletUnavailableException("fake wallet is down")
        if (holdId in captured) return  // idempotent, like the real one
        captured[holdId] = held.remove(holdId) ?: throw IllegalStateException("hold $holdId is not held")
    }

    companion object {
        const val DEFAULT_BALANCE = 1_000_000L
    }
}

// Import this into a test class to replace the real gRPC wallet client with the fake.
// @Primary: there are now two WalletClient beans; this one wins when BidService asks for one.
@TestConfiguration
class FakeWalletConfig {
    @Bean
    @Primary
    fun fakeWalletClient() = FakeWalletClient()
}