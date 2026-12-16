package com.example.auctionsystem.wallet

// Business failures. The gRPC layer turns each kind into one status code.
sealed class WalletException(message: String) : RuntimeException(message)

// -> FAILED_PRECONDITION
class InsufficientFundsException(userId: String, amountCents: Long, availableCents: Long) :
    WalletException("$userId cannot hold $amountCents, only $availableCents is available")

// -> NOT_FOUND
class HoldNotFoundException(holdId: Any) : WalletException("hold $holdId not found")

// -> FAILED_PRECONDITION: e.g. capturing a hold that was already released
class HoldStateException(message: String) : WalletException(message)