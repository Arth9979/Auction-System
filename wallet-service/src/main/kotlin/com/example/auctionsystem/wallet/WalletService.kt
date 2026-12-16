package com.example.auctionsystem.wallet

import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class WalletService(
    private val wallets: WalletRepository,
    private val holds: HoldRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(WalletService::class.java)

    @Transactional
    fun deposit(userId: String, amountCents: Long): WalletEntity {
        wallets.deposit(userId, amountCents)
        log.info("Deposit of {} for {}", amountCents, userId)
        return wallets.findByIdOrNull(userId)!!
    }

    // A user who never deposited simply has an empty wallet.
    @Transactional(readOnly = true)
    fun get(userId: String): WalletEntity =
        wallets.findByIdOrNull(userId) ?: WalletEntity(userId, balanceCents = 0, heldCents = 0)

    // Idempotent by holdId: calling it again with the same holdId returns the first result
    // and does not reserve the money a second time.
    @Transactional
    fun reserve(holdId: UUID, userId: String, amountCents: Long, auctionId: Long): HoldEntity {
        // Lock the wallet row FIRST. Every operation on this user's money now waits for us,
        // so the checks below cannot be invalidated by a concurrent request.
        val wallet = wallets.findForUpdate(userId)

        // Retry of a request we already handled? Then answer the same as last time.
        holds.findByIdOrNull(holdId)?.let { existing ->
            if (existing.userId != userId || existing.amountCents != amountCents || existing.auctionId != auctionId) {
                throw HoldStateException("hold $holdId was already used for a different reservation")
            }
            log.debug("Reserve {} repeated, returning the existing hold", holdId)
            return existing
        }

        if (wallet == null || wallet.availableCents < amountCents) {
            throw InsufficientFundsException(userId, amountCents, wallet?.availableCents ?: 0)
        }
        wallet.heldCents += amountCents
        val now = now()
        val hold = holds.save(HoldEntity(holdId, userId, amountCents, auctionId, HoldStatus.HELD, now, now))
        log.info("Hold {} of {} for {} (auction {})", holdId, amountCents, userId, auctionId)
        return hold
    }

    // HELD -> RELEASED: the money becomes available again. Repeating it changes nothing.
    @Transactional
    fun release(holdId: UUID): HoldEntity {
        val hold = holds.findForUpdate(holdId) ?: throw HoldNotFoundException(holdId)
        when (hold.status) {
            HoldStatus.RELEASED -> return hold
            HoldStatus.CAPTURED -> throw HoldStateException("hold $holdId was already captured")
            HoldStatus.HELD -> {}
        }
        val wallet = wallets.findForUpdate(hold.userId)!!
        wallet.heldCents -= hold.amountCents
        hold.status = HoldStatus.RELEASED
        hold.updatedAt = now()
        log.info("Hold {} released, {} available again for {}", holdId, hold.amountCents, hold.userId)
        return hold
    }

    // HELD -> CAPTURED: the money leaves the wallet (the user won). Repeating it changes nothing.
    @Transactional
    fun capture(holdId: UUID): HoldEntity {
        val hold = holds.findForUpdate(holdId) ?: throw HoldNotFoundException(holdId)
        when (hold.status) {
            HoldStatus.CAPTURED -> return hold
            HoldStatus.RELEASED -> throw HoldStateException("hold $holdId was already released")
            HoldStatus.HELD -> {}
        }
        val wallet = wallets.findForUpdate(hold.userId)!!
        wallet.heldCents -= hold.amountCents
        wallet.balanceCents -= hold.amountCents
        hold.status = HoldStatus.CAPTURED
        hold.updatedAt = now()
        log.info("Hold {} captured: {} paid by {}", holdId, hold.amountCents, hold.userId)
        return hold
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}