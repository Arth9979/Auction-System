package com.example.auctionsystem.auction

import com.example.auctionsystem.proto.wallet.v1.WalletServiceGrpc
import com.example.auctionsystem.proto.wallet.v1.releaseFundsRequest
import com.example.auctionsystem.proto.wallet.v1.reserveFundsRequest
import com.example.auctionsystem.proto.wallet.v1.captureFundsRequest
import io.grpc.Status
import io.grpc.StatusRuntimeException
import org.springframework.beans.factory.annotation.Value
import org.springframework.grpc.client.GrpcChannelFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit

// What BidService needs from the wallet. An interface, so tests can use a fake instead of a real server.
interface WalletClient {
    // Holds the money. Throws InsufficientFundsException (wallet said no) or
    // WalletUnavailableException (no clear answer: the hold may or may not exist).
    fun reserve(holdId: UUID, userId: String, amountCents: Long, auctionId: Long)

    // Gives held money back. Safe to repeat. Throws if the wallet cannot be reached.
    fun release(holdId: UUID)

    fun capture(holdId: UUID)
}

@Component
class GrpcWalletClient(
    channels: GrpcChannelFactory,
    @Value("\${wallet.deadline}") private val deadline: Duration,
) : WalletClient {

    // One channel (one HTTP/2 connection, reused for every call), configured by
    // spring.grpc.client.channel.wallet.* in application.properties.
    // Blocking stub: BidService is plain blocking code (JDBC, TransactionTemplate) on an IO thread,
    // so a blocking call fits; the coroutine stub would need runBlocking around every call.
    private val stub = WalletServiceGrpc.newBlockingStub(channels.createChannel("wallet"))

    override fun reserve(holdId: UUID, userId: String, amountCents: Long, auctionId: Long) {
        try {
            withDeadline().reserveFunds(
                reserveFundsRequest {
                    this.holdId = holdId.toString()
                    this.userId = userId
                    this.amountCents = amountCents
                    this.auctionId = auctionId
                },
            )
        } catch (e: StatusRuntimeException) {
            if (e.status.code == Status.Code.FAILED_PRECONDITION) {
                throw InsufficientFundsException(e.status.description ?: "insufficient funds")
            }
            // DEADLINE_EXCEEDED, UNAVAILABLE, ...: we don't know whether the hold was made.
            throw WalletUnavailableException("wallet did not confirm hold $holdId: ${e.status.code}", e)
        }
    }

    override fun release(holdId: UUID) {
        try {
            withDeadline().releaseFunds(releaseFundsRequest { this.holdId = holdId.toString() })
        } catch (e: StatusRuntimeException) {
            // The hold was never created (e.g. the reserve never reached the wallet): nothing to give back.
            if (e.status.code == Status.Code.NOT_FOUND) return
            throw e
        }
    }

    override fun capture(holdId: UUID) {
        withDeadline().captureFunds(captureFundsRequest { this.holdId = holdId.toString() })
    }

    // A deadline is a point in time, so it must be set per call: withDeadlineAfter computes
    // "now + deadline" when it is called. A stub created once with a deadline would expire for good.
    private fun withDeadline() = stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
}