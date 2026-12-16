package com.example.auctionsystem.wallet

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table

// One row of the "wallets" table.
@Entity
@Table(name = "wallets")
class WalletEntity(
    // No @GeneratedValue: the id is the user id, which we already know.
    @Id
    var userId: String,

    @Column(nullable = false)
    var balanceCents: Long,

    @Column(nullable = false)
    var heldCents: Long,
) {
    // Money that is not set aside for a bid.
    val availableCents: Long get() = balanceCents - heldCents
}