package com.example.auctionsystem.wallet

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringBootTest(properties = ["spring.grpc.server.port=0"])
@Testcontainers
class WalletServiceTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Autowired lateinit var walletService: WalletService

    // Each test uses its own user, so tests don't see each other's money.
    private fun newUser(depositCents: Long): String {
        val userId = "user-${UUID.randomUUID()}"
        walletService.deposit(userId, depositCents)
        return userId
    }

    @Test
    fun `deposits add up and a new user has an empty wallet`() {
        val user = newUser(1000)
        walletService.deposit(user, 500)
        assertEquals(1500, walletService.get(user).balanceCents)
        assertEquals(0, walletService.get("nobody").balanceCents)
    }

    @Test
    fun `reserve is idempotent by hold id`() {
        val user = newUser(1000)
        val holdId = UUID.randomUUID()

        walletService.reserve(holdId, user, 400, auctionId = 1)
        walletService.reserve(holdId, user, 400, auctionId = 1)  // a retry: must not hold the money twice

        val wallet = walletService.get(user)
        assertEquals(400, wallet.heldCents)
        assertEquals(600, wallet.availableCents)
        // Same id, different content: a bug in the caller, not a retry.
        assertFailsWith<HoldStateException> { walletService.reserve(holdId, user, 999, auctionId = 1) }
    }

    @Test
    fun `cannot hold more than is available`() {
        val user = newUser(1000)
        walletService.reserve(UUID.randomUUID(), user, 700, auctionId = 1)
        assertFailsWith<InsufficientFundsException> { walletService.reserve(UUID.randomUUID(), user, 400, auctionId = 2) }
        assertFailsWith<InsufficientFundsException> { walletService.reserve(UUID.randomUUID(), "nobody", 1, auctionId = 1) }
    }

    @Test
    fun `release and capture move the money and are idempotent`() {
        val user = newUser(1000)
        val lost = UUID.randomUUID()
        val won = UUID.randomUUID()
        walletService.reserve(lost, user, 300, auctionId = 1)
        walletService.reserve(won, user, 500, auctionId = 2)

        walletService.release(lost)
        walletService.release(lost)   // repeated: no change
        walletService.capture(won)
        walletService.capture(won)    // repeated: no change

        val wallet = walletService.get(user)
        assertEquals(500, wallet.balanceCents)  // 1000 - 500 paid
        assertEquals(0, wallet.heldCents)
        assertFailsWith<HoldStateException> { walletService.capture(lost) }
        assertFailsWith<HoldStateException> { walletService.release(won) }
        assertFailsWith<HoldNotFoundException> { walletService.release(UUID.randomUUID()) }
    }

    @Test
    fun `concurrent reserves never overspend`() {
        val user = newUser(1000)

        // 10 bids of 300 at the same moment on a 1000 wallet: only 3 can fit.
        val results = runAtTheSameTime(10) { i -> walletService.reserve(UUID.randomUUID(), user, 300, auctionId = i.toLong()) }

        assertEquals(3, results.count { it.isSuccess })
        assertTrue(results.mapNotNull { it.exceptionOrNull() }.all { it is InsufficientFundsException })
        assertEquals(900, walletService.get(user).heldCents)
    }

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