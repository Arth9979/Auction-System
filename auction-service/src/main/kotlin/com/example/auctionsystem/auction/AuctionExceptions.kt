package com.example.auctionsystem.auction

// Business failures. The gRPC layer turns each kind into one status code.
sealed class AuctionException(message: String) : RuntimeException(message)

// -> NOT_FOUND
class AuctionNotFoundException(auctionId: Long) : AuctionException("auction $auctionId not found")

// -> FAILED_PRECONDITION: the bid breaks a rule (auction closed, seller bidding, amount too low)
open class BidRejectedException(message: String) : AuctionException(message)

class BidTooLowException(amountCents: Long, val minimumCents: Long) :
    BidRejectedException("bid of $amountCents is too low, the minimum is $minimumCents")

// -> ABORTED: the bid was fine when it arrived, but a concurrent bid won the race
class ConcurrentBidException(message: String) : AuctionException(message)