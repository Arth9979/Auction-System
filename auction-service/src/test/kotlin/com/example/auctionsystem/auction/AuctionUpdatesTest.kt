package com.example.auctionsystem.auction

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import kotlin.test.assertEquals

// Updates travel through Postgres (NOTIFY / LISTEN), so every replica's watchers get every update.
@SpringBootTest(properties = ["spring.grpc.server.port=0"])
@Testcontainers
@Import(FakeWalletConfig::class)
class AuctionUpdatesTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Autowired lateinit var updates: AuctionUpdates
    @Autowired lateinit var jdbc: JdbcTemplate

    @Test
    fun `a published update comes back through Postgres to this replica's watchers`() = runBlocking {
        val bid = AuctionUpdate.BidPlaced(1001, bidId = 7, bidderId = "bob", amountCents = 600,
            placedAt = Instant.now().truncatedTo(ChronoUnit.MICROS))
        // UNDISPATCHED: subscribe right now, before publishing (no replay: anything earlier is not seen).
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { updates.flow.first { it.auctionId == 1001L } }
        }

        updates.publish(bid)

        assertEquals(bid, received.await())
    }

    @Test
    fun `an update sent by another replica reaches this replica's watchers`() = runBlocking {
        // Another replica shares nothing with this one but the database. Play its part with plain SQL.
        val closed = AuctionUpdate.Closed(1002, winnerId = "carol", finalPriceCents = 700)
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { updates.flow.first { it.auctionId == 1002L } }
        }

        val payload = Base64.getEncoder().encodeToString(closed.toEvent().toByteArray())
        jdbc.queryForList("SELECT pg_notify(?, ?)", AuctionUpdates.CHANNEL, payload)

        assertEquals(closed, received.await())
    }
}