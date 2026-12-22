package com.example.auctionsystem.auction

import com.example.auctionsystem.proto.auction.v1.AuctionEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.postgresql.PGConnection
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

// Fans each update out to every watcher, on EVERY replica of auction-service.
//
// With two replicas, a bid placed on replica A must also reach watchers connected to replica B, but the
// two processes share no memory. They do share the database, and Postgres can pass messages:
//   publish():  NOTIFY auction_updates, '<update>'   -> Postgres hands it to every connection that is
//   listener:   LISTEN auction_updates                  listening, i.e. one per replica (this one included)
// Each replica's listener then puts the update into its own in-memory SharedFlow, exactly as before.
@Component
class AuctionUpdates(
    private val dataSource: DataSource,
    private val jdbc: JdbcTemplate,
) : SmartLifecycle {

    private val log = LoggerFactory.getLogger(AuctionUpdates::class.java)

    // Unchanged from milestone 4: one buffer per process, DROP_OLDEST so a slow watcher never blocks anyone.
    private val updates = MutableSharedFlow<AuctionUpdate>(
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val flow: SharedFlow<AuctionUpdate> = updates.asSharedFlow()

    // Sends the update to all replicas. Call it after the change has committed (BidService, AuctionCloser).
    // The payload must be text: the protobuf bytes, Base64-encoded. (Postgres limits it to 8000 bytes; ours are ~100.)
    fun publish(update: AuctionUpdate) {
        val payload = Base64.getEncoder().encodeToString(update.toEvent().toByteArray())
        try {
            jdbc.queryForList("SELECT pg_notify(?, ?)", CHANNEL, payload)
        } catch (e: Exception) {
            // The change itself is committed; only the live notification is lost. Watchers see it in
            // the next snapshot. Do not turn a successful bid into an error for the bidder.
            log.warn("Could not publish {}: {}", update, e.message)
        }
    }

    // ---------------- the listener: one thread per replica, with its own database connection ----------------

    @Volatile private var running = false
    private var listener: Thread? = null

    // SmartLifecycle: Spring calls start() during startup and stop() during shutdown.
    // Phase 0 starts before the gRPC server (which starts last), so no watcher can connect before we listen.
    override fun getPhase() = 0

    override fun isRunning() = running

    override fun start() {
        running = true
        val listening = CountDownLatch(1)
        listener = Thread.ofPlatform().name("auction-updates-listener").daemon().start { listen(listening) }
        // Wait until LISTEN has run: an update published before that would never reach us.
        if (!listening.await(10, TimeUnit.SECONDS)) log.warn("Not listening for auction updates yet")
    }

    override fun stop() {
        running = false
        listener?.join(5_000)   // the loop notices within a second (the getNotifications timeout)
    }

    private fun listen(listening: CountDownLatch) {
        while (running) {
            try {
                // Borrowed from the connection pool and kept: LISTEN belongs to one connection, and it has
                // to stay open to receive anything. (The pool has 10; this uses one of them permanently.)
                dataSource.connection.use { connection ->
                    connection.createStatement().use { it.execute("LISTEN $CHANNEL") }
                    log.info("Listening for auction updates on channel '{}'", CHANNEL)
                    listening.countDown()
                    val postgres = connection.unwrap(PGConnection::class.java)
                    while (running) {
                        // Blocks for up to 1 second waiting for notifications, then returns what arrived.
                        for (notification in postgres.getNotifications(1_000)) receive(notification.parameter)
                    }
                }
            } catch (e: Exception) {
                if (!running) break
                // Database restarted or the connection broke: connect again. (Updates sent meanwhile are lost.)
                log.warn("Lost the LISTEN connection, reconnecting in 1s: {}", e.message)
                Thread.sleep(1_000)
            }
        }
    }

    private fun receive(payload: String) {
        val update = AuctionEvent.parseFrom(Base64.getDecoder().decode(payload)).toUpdate()
        if (update == null) {
            log.warn("Ignoring an auction update of a type this version does not know")
            return
        }
        updates.tryEmit(update)
    }

    companion object {
        const val CHANNEL = "auction_updates"
    }
}