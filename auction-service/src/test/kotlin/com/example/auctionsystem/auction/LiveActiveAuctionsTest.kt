package com.example.auctionsystem.auction
import org.springframework.context.annotation.Import
import jakarta.persistence.EntityManagerFactory
import org.hibernate.SessionFactory
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals

@SpringBootTest(
    properties = [
        "spring.grpc.server.port=0",
        // Print every SQL statement Hibernate sends, so the N+1 is visible in the test output.
        "logging.level.org.hibernate.SQL=DEBUG",
        // Let Hibernate count statements, so the test can assert on the number.
        "spring.jpa.properties.hibernate.generate_statistics=true",
        // ...but don't print a statistics summary after every transaction.
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN",
    ],
)
@Testcontainers
@Import(FakeWalletConfig::class)
class ListActiveAuctionsTest {

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18")
    }

    @Autowired lateinit var auctionService: AuctionService
    @Autowired lateinit var bidService: BidService
    @Autowired lateinit var entityManagerFactory: EntityManagerFactory

    @Test
    fun `lists active auctions with their bids in a single query`() {
        // 5 open auctions with 2 bids each, plus 1 that has already ended (must not be listed).
        repeat(5) { i ->
            val id = auctionService.create("seller", "Item $i", 100, 10, Instant.now().plus(Duration.ofHours(1 + i.toLong()))).id!!
            bidService.placeBid(id, "alice", 100)
            bidService.placeBid(id, "bob", 110)
        }
        auctionService.create("seller", "Ended", 100, 10, Instant.now().minus(Duration.ofMinutes(1)))

        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
        statistics.clear()

        println("----- listActive() starts -----")
        val active = auctionService.listActive()
        println("----- listActive() done -----")
        val statements = statistics.prepareStatementCount

        // Read the bids AFTER the transaction has ended, exactly like the gRPC layer does in toProto().
        assertEquals(listOf("Item 0", "Item 1", "Item 2", "Item 3", "Item 4"), active.map { it.title })
        active.forEach { auction -> assertEquals(listOf(110L, 100L), auction.bids.map { it.amountCents }) }

        assertEquals(1, statements, "listActive() should need 1 SQL statement, but sent $statements")
    }
}