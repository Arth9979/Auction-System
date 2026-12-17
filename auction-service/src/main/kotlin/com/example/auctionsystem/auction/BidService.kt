package com.example.auctionsystem.auction

import org.slf4j.LoggerFactory
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// The result of a successful bid: the new bid, the auction right after it,
// and the hold of the bidder who was leading before (null for the first bid).
data class PlacedBid(val bid: BidEntity, val auction: AuctionEntity, val previousHoldId: UUID?)

// Placing a bid is a small saga: it changes two databases (wallets_db through the wallet-service,
// auctions_db here), and no single transaction can cover both. So each step is a local action,
// and if a later step fails we run a compensating action that undoes an earlier one.
@Service
class BidService(
    private val auctions: AuctionRepository,
    private val bids: BidRepository,
    private val wallet: WalletClient,
    private val updates: AuctionUpdates,
    private val transaction: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(BidService::class.java)

    // No @Transactional here on purpose: step 2 is a network call to the wallet,
    // and no database transaction may stay open while we wait for it.
    fun placeBid(auctionId: Long, bidderId: String, amountCents: Long): PlacedBid {
        // 1. Pre-check (read only). Rejects hopeless bids before we touch anyone's money.
        val current = auctions.findById(auctionId).orElseThrow { AuctionNotFoundException(auctionId) }
        current.checkBid(bidderId, amountCents, now())

        // 2. Hold the money. The hold id is chosen once, here, so retries never create a second hold.
        val holdId = UUID.randomUUID()
        try {
            wallet.reserve(holdId, bidderId, amountCents, auctionId)
        } catch (e: WalletUnavailableException) {
            // No clear answer: maybe the wallet made the hold and only the reply was lost.
            // Releasing is safe either way (an unknown hold is simply "nothing to release").
            releaseQuietly(holdId, "reserve outcome unknown")
            throw e
        }
        // (InsufficientFundsException needs no compensation: the wallet said no, nothing was held.)

        // 3. Short database transaction, retried on version conflicts.
        val placed = try {
            acceptWithRetries(auctionId, bidderId, amountCents, holdId)
        } catch (e: Exception) {
            // The bid was not saved (lost a race, or the database failed): compensate, give the money back.
            releaseQuietly(holdId, "bid not accepted")
            throw e
        }

        // 4. Committed. The previous leader has been outbid: free their money.
        placed.previousHoldId?.let { releaseQuietly(it, "outbid on auction $auctionId") }
        // 5. Tell the watchers. After the commit, so nobody ever sees a bid that was rolled back.
        updates.publish(placed.bid.toUpdate())
        return placed
    }

    private fun acceptWithRetries(auctionId: Long, bidderId: String, amountCents: Long, holdId: UUID): PlacedBid {
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                return transaction.execute { acceptInTransaction(auctionId, bidderId, amountCents, holdId) }
            } catch (e: OptimisticLockingFailureException) {
                log.debug("Bid on auction {} by {}: version conflict on attempt {}", auctionId, bidderId, attempt)
            } catch (e: BidTooLowException) {
                // It passed the pre-check, so another bid got in between: we lost a race.
                throw ConcurrentBidException("outbid by a concurrent bid, the minimum is now ${e.minimumCents}")
            }
        }
        throw ConcurrentBidException("too many concurrent bids on auction $auctionId, try again")
    }

    private fun acceptInTransaction(auctionId: Long, bidderId: String, amountCents: Long, holdId: UUID): PlacedBid {
        // Read the auction again: it may have changed since the pre-check.
        val auction = auctions.findById(auctionId).orElseThrow { AuctionNotFoundException(auctionId) }
        // Remember whose money backs the current leading bid, before acceptBid replaces it.
        val previousHoldId = auction.currentHoldId
        val bid = bids.save(auction.acceptBid(bidderId, amountCents, holdId, now()))
        // Send the UPDATE now, inside this attempt, so a version conflict is thrown here and not at commit.
        auctions.flush()
        log.info("Bid {} on auction {}: {} by {}", bid.id, auctionId, amountCents, bidderId)
        return PlacedBid(bid, auction, previousHoldId)
    }

    // Compensation must not hide the real result of the bid, so a failure here is logged, not thrown.
    // Known gap, kept on purpose: nothing retries it later (no outbox / reconciler),
    // so the money stays held until someone fixes it by hand.
    private fun releaseQuietly(holdId: UUID, reason: String) {
        try {
            wallet.release(holdId)
            log.debug("Released hold {} ({})", holdId, reason)
        } catch (e: Exception) {
            log.error("Could not release hold {} ({}): the money stays held", holdId, reason, e)
        }
    }

    // Postgres stores microseconds, so drop anything finer.
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    companion object {
        const val MAX_ATTEMPTS = 3
    }
}

private fun BidEntity.toUpdate() = AuctionUpdate.BidPlaced(
    auctionId = checkNotNull(auction.id),
    bidId = checkNotNull(id),
    bidderId = bidderId,
    amountCents = amountCents,
    placedAt = placedAt,
)