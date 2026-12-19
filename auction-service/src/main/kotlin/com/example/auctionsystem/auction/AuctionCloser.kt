package com.example.auctionsystem.auction

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.domain.Limit
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

// The background job that ends auctions. Each run has two steps:
//   1. close:  OPEN auctions past ends_at become CLOSED (one short transaction), watchers are told.
//   2. settle: for CLOSED auctions not paid yet, capture the winner's hold in the wallet.
// They are separate because step 2 is a network call, and no transaction may stay open during one.
// If a capture fails (wallet down), the auction stays unsettled and the next run tries again.
@Component
class AuctionCloser(
    private val auctions: AuctionRepository,
    private val wallet: WalletClient,
    private val updates: AuctionUpdates,
    private val transaction: TransactionTemplate,
    private val clock: Clock,
    @Value("\${auction.closer.batch-size}") private val batchSize: Int,
) {
    private val log = LoggerFactory.getLogger(AuctionCloser::class.java)

    // fixedDelay: wait this long after one run ENDS before starting the next, so runs never overlap
    // inside this process. (Other replicas run their own closer; SKIP LOCKED keeps them apart.)
    @Scheduled(fixedDelayString = "\${auction.closer.interval}")
    fun run() {
        closeDue()
        settlePending()
    }

    // Step 1. Returns what it closed (tests use that).
    fun closeDue(): List<AuctionUpdate.Closed> {
        val now = now()
        val closed = transaction.execute {
            auctions.lockDueForClosing(now, batchSize).map { auction ->
                auction.close(now)   // dirty checking: Hibernate writes the UPDATE at commit
                AuctionUpdate.Closed.of(auction)
            }
        }
        // Committed: now tell the watchers (never before the commit, like BidService).
        for (update in closed) {
            log.info("Auction {} closed: winner {} at {}", update.auctionId, update.winnerId ?: "none", update.finalPriceCents)
            updates.publish(update)
        }
        return closed
    }

    // Step 2. Returns how many auctions were settled.
    fun settlePending(): Int {
        var settled = 0
        for (pending in auctions.findPendingCaptures(AuctionStatus.CLOSED, Limit.of(batchSize))) {
            try {
                wallet.capture(pending.holdId)
            } catch (e: Exception) {
                log.warn("Auction {}: capture of hold {} failed, will retry: {}", pending.auctionId, pending.holdId, e.message)
                continue
            }
            transaction.execute { auctions.markSettled(pending.auctionId, now()) }
            log.info("Auction {} settled: hold {} captured", pending.auctionId, pending.holdId)
            settled++
        }
        return settled
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}