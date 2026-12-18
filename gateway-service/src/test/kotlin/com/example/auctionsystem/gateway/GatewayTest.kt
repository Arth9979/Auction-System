package com.example.auctionsystem.gateway

import io.grpc.Server
import io.grpc.ServerBuilder
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,   // a real Tomcat on a free port
    properties = ["gateway.heartbeat=200ms"],                     // so a closed client is noticed quickly
)
class GatewayTest {

    @LocalServerPort
    private var port = 0

    private val http = HttpClient.newHttpClient()

    @Test
    fun `create copies the X-User-Id header into the gRPC request and returns 201`() {
        val response = send(
            post("/auctions", """{"title":"Lamp","startingPriceCents":500,"minIncrementCents":100,"endsAt":"2030-01-01T12:00:00Z"}""")
                .header("X-User-Id", "alice"),
        )

        assertEquals(201, response.statusCode())
        assertEquals("/auctions/7", response.headers().firstValue("Location").orElse(null))
        assertTrue(""""sellerId":"alice"""" in response.body(), response.body())
        assertEquals("alice", fake.lastCreate?.sellerId)
    }

    @Test
    fun `a missing X-User-Id header is a 400 problem`() {
        val response = send(post("/auctions/7/bids", """{"amountCents":600}"""))

        assertEquals(400, response.statusCode())
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElse(null))
    }

    @Test
    fun `gRPC status codes become HTTP problem details`() {
        val notFound = send(get("/auctions/99"))
        assertEquals(404, notFound.statusCode())
        assertTrue(""""grpcStatus":"NOT_FOUND"""" in notFound.body(), notFound.body())

        val rejected = send(post("/auctions/7/bids", """{"amountCents":600}""").header("X-User-Id", "bob"))
        assertEquals(409, rejected.statusCode())
        assertTrue("insufficient funds" in rejected.body(), rejected.body())
    }

    @Test
    fun `stream sends SSE events and closing it cancels the gRPC watch`() {
        fake.watchCancelled = CountDownLatch(1)
        val response = http.send(get("/auctions/7/stream").build(), HttpResponse.BodyHandlers.ofInputStream())
        assertEquals(200, response.statusCode())

        // Read lines until the bid event has arrived.
        val lines = response.body().bufferedReader()
        val received = mutableListOf<String>()
        while (received.none { it.startsWith("event:bid") }) {
            received += lines.readLine() ?: break
        }
        assertTrue(received.any { it.startsWith("event:snapshot") }, received.toString())

        response.body().close() // the browser tab closes
        assertTrue(fake.watchCancelled.await(5, TimeUnit.SECONDS), "gRPC watch was not cancelled")
    }

    private fun get(path: String) = HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).GET()

    private fun post(path: String, json: String) =
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))

    private fun send(request: HttpRequest.Builder): HttpResponse<String> =
        http.send(request.build(), HttpResponse.BodyHandlers.ofString())

    companion object {
        private val fake = FakeAuctionService()

        // A real gRPC server on a free port (0 = let the OS pick), playing auction-service.
        private val server: Server = ServerBuilder.forPort(0).addService(fake).build().start()

        // Point the gateway's "auction" channel at it before Spring starts.
        @JvmStatic
        @DynamicPropertySource
        fun grpcTargets(registry: DynamicPropertyRegistry) {
            registry.add("spring.grpc.client.channel.auction.target") { "static://localhost:${server.port}" }
        }

        @JvmStatic
        @AfterAll
        fun stopServer() {
            server.shutdownNow()
        }
    }
}
