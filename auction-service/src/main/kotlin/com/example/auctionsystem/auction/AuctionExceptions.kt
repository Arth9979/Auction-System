package com.example.auctionsystem.auction

// Business failures. The gRPC layer turns each kind into one status code.
sealed class AuctionException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

// -> NOT_FOUND
class AuctionNotFoundException(auctionId: Long) : AuctionException("auction $auctionId not found")

// -> FAILED_PRECONDITION: the bid breaks a rule (auction closed, seller bidding, amount too low, no money)
open class BidRejectedException(message: String) : AuctionException(message)

class BidTooLowException(amountCents: Long, val minimumCents: Long) :
    BidRejectedException("bid of $amountCents is too low, the minimum is $minimumCents")

// The wallet refused to hold the money.
class InsufficientFundsException(message: String) : BidRejectedException(message)

// -> ABORTED: the bid was fine when it arrived, but a concurrent bid won the race
class ConcurrentBidException(message: String) : AuctionException(message)

// -> UNAVAILABLE: the wallet did not answer in time (or at all), so the bid could not be placed
class WalletUnavailableException(message: String, cause: Throwable? = null) : AuctionException(message, cause)