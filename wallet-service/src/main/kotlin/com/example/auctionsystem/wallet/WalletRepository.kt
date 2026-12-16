package com.example.auctionsystem.wallet

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface WalletRepository : JpaRepository<WalletEntity, String> {

    // SELECT ... FOR UPDATE: reads the wallet and LOCKS its row until this transaction ends.
    // Another transaction asking for the same row waits here until we commit or roll back.
    // So two operations on one user's wallet run one after the other, never interleaved.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WalletEntity w where w.userId = :userId")
    fun findForUpdate(userId: String): WalletEntity?

    // Create the wallet on the first deposit, or add to it, in ONE atomic statement.
    // (Find-then-insert would break when two first deposits race: both find nothing, both insert.)
    // nativeQuery: this is real Postgres SQL, because JPQL has no "ON CONFLICT".
    @Modifying
    @Query(
        value = """
            INSERT INTO wallets (user_id, balance_cents, held_cents) VALUES (:userId, :amountCents, 0)
            ON CONFLICT (user_id) DO UPDATE SET balance_cents = wallets.balance_cents + EXCLUDED.balance_cents
        """,
        nativeQuery = true,
    )
    fun deposit(userId: String, amountCents: Long)
}

interface HoldRepository : JpaRepository<HoldEntity, UUID> {

    // Locks the hold row, so a Release and a Capture of the same hold cannot both go through.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from HoldEntity h where h.id = :id")
    fun findForUpdate(id: UUID): HoldEntity?
}