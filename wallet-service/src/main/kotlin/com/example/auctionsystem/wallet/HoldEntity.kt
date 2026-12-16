package com.example.auctionsystem.wallet

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

enum class HoldStatus { HELD, RELEASED, CAPTURED }

// One row of the "holds" table: money set aside in a wallet for one bid.
@Entity
@Table(name = "holds")
class HoldEntity(
    // Chosen by the caller (auction-service), not generated: this is the idempotency key.
    @Id
    var id: UUID,

    // Just the user id, not a @ManyToOne to WalletEntity: we never navigate from a hold to its wallet
    // object, and a plain column keeps the queries obvious. The foreign key is still in the migration.
    @Column(nullable = false)
    var userId: String,

    @Column(nullable = false)
    var amountCents: Long,

    @Column(nullable = false)
    var auctionId: Long,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: HoldStatus,

    @Column(nullable = false)
    var createdAt: Instant,

    @Column(nullable = false)
    var updatedAt: Instant,
)