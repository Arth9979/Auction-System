package com.example.auctionsystem.auction

import org.slf4j.LoggerFactory
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

// The result of a successful bid: the new bid and the auction right after it.
data class PlacedBid(val bid: BidEntity, val auction: AuctionEntity)

@Service
class BidService(
    private val auctions: AuctionRepository,
    private val bids: BidRepository,
    private val transaction: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(BidService::class.java)

    // No @Transactional here on purpose: from milestone 3, step 2 is a network call to the wallet,
    // and no database transaction may stay open while we wait for it.
    fun placeBid(auctionId: Long, bidderId: String, amountCents: Long): PlacedBid {
        // 1. Pre-check (read only). Rejects hopeless bids before we touch anyone's money.
        val current = auctions.findById(auctionId).orElseThrow { AuctionNotFoundException(auctionId) }
        current.checkBid(bidderId, amountCents, now())

        // 2. Milestone 3: wallet.reserveFunds(bidderId, amountCents, holdId).
        //    The hold id is chosen once, here, so a retry below never creates a second hold.
        val holdId = UUID.randomUUID()

        // 3. Short transaction, retried when another bid changed the auction first.
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                return transaction.execute { acceptInTransaction(auctionId, bidderId, amountCents, holdId) }!!
                // 4. Milestone 3/4: the transaction has committed. Release the previous winner's hold
                //    and publish a live event here.
            } catch (e: OptimisticLockingFailureException) {
                log.debug("Bid on auction {} by {}: version conflict on attempt {}", auctionId, bidderId, attempt)
            } catch (e: BidTooLowException) {
                // It passed the pre-check, so another bid got in between: we lost a race.
                // Milestone 3: release the hold here (compensation).
                throw ConcurrentBidException("outbid by a concurrent bid, the minimum is now ${e.minimumCents}")
            }
        }
        // Milestone 3: release the hold here too.
        throw ConcurrentBidException("too many concurrent bids on auction $auctionId, try again")
    }

    private fun acceptInTransaction(auctionId: Long, bidderId: String, amountCents: Long, holdId: UUID): PlacedBid {
        // Read the auction again: it may have changed since the pre-check.
        val auction = auctions.findById(auctionId).orElseThrow { AuctionNotFoundException(auctionId) }
        val bid = bids.save(auction.acceptBid(bidderId, amountCents, holdId, now()))
        // Send the UPDATE now, inside this attempt, so a version conflict is thrown here and not at commit.
        auctions.flush()
        log.info("Bid {} on auction {}: {} by {}", bid.id, auctionId, amountCents, bidderId)
        return PlacedBid(bid, auction)
    }

    // Postgres stores microseconds, so drop anything finer.
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    companion object {
        const val MAX_ATTEMPTS = 3
    }
}