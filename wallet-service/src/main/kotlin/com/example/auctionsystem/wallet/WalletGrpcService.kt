package com.example.auctionsystem.wallet

import com.example.auctionsystem.proto.wallet.v1.CaptureFundsRequest
import com.example.auctionsystem.proto.wallet.v1.DepositRequest
import com.example.auctionsystem.proto.wallet.v1.GetBalanceRequest
import com.example.auctionsystem.proto.wallet.v1.Hold
import com.example.auctionsystem.proto.wallet.v1.ReleaseFundsRequest
import com.example.auctionsystem.proto.wallet.v1.ReserveFundsRequest
import com.example.auctionsystem.proto.wallet.v1.Wallet
import com.example.auctionsystem.proto.wallet.v1.WalletServiceGrpcKt
import com.example.auctionsystem.proto.wallet.v1.hold
import com.example.auctionsystem.proto.wallet.v1.wallet
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Service
import java.util.UUID
import com.example.auctionsystem.proto.wallet.v1.HoldStatus as ProtoHoldStatus

// The gRPC adapter: checks the shape of requests, calls WalletService, converts results and errors.
@Service
class WalletGrpcService(private val walletService: WalletService) : WalletServiceGrpcKt.WalletServiceCoroutineImplBase() {

    override suspend fun deposit(request: DepositRequest): Wallet {
        val userId = requireUserId(request.userId)
        if (request.amountCents <= 0) throw invalid("amount_cents must be positive")
        return call { walletService.deposit(userId, request.amountCents).toProto() }
    }

    override suspend fun getBalance(request: GetBalanceRequest): Wallet {
        val userId = requireUserId(request.userId)
        return call { walletService.get(userId).toProto() }
    }

    override suspend fun reserveFunds(request: ReserveFundsRequest): Hold {
        val holdId = parseHoldId(request.holdId)
        val userId = requireUserId(request.userId)
        if (request.amountCents <= 0) throw invalid("amount_cents must be positive")
        return call { walletService.reserve(holdId, userId, request.amountCents, request.auctionId).toProto() }
    }

    override suspend fun releaseFunds(request: ReleaseFundsRequest): Hold {
        val holdId = parseHoldId(request.holdId)
        return call { walletService.release(holdId).toProto() }
    }

    override suspend fun captureFunds(request: CaptureFundsRequest): Hold {
        val holdId = parseHoldId(request.holdId)
        return call { walletService.capture(holdId).toProto() }
    }

    private suspend fun <T> call(block: () -> T): T =
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: WalletException) {
            val status = when (e) {
                is InsufficientFundsException -> Status.FAILED_PRECONDITION
                is HoldStateException -> Status.FAILED_PRECONDITION
                is HoldNotFoundException -> Status.NOT_FOUND
            }
            throw StatusException(status.withDescription(e.message))
        }

    private fun requireUserId(userId: String): String =
        userId.trim().ifEmpty { throw invalid("user_id must not be empty") }

    private fun parseHoldId(holdId: String): UUID =
        try {
            UUID.fromString(holdId)
        } catch (e: IllegalArgumentException) {
            throw invalid("hold_id must be a UUID")
        }

    private fun invalid(description: String) =
        StatusException(Status.INVALID_ARGUMENT.withDescription(description))
}

private fun WalletEntity.toProto(): Wallet {
    val entity = this
    return wallet {
        userId = entity.userId
        balanceCents = entity.balanceCents
        heldCents = entity.heldCents
        availableCents = entity.availableCents
    }
}

private fun HoldEntity.toProto(): Hold {
    val entity = this
    return hold {
        holdId = entity.id.toString()
        userId = entity.userId
        amountCents = entity.amountCents
        auctionId = entity.auctionId
        status = when (entity.status) {
            HoldStatus.HELD -> ProtoHoldStatus.HOLD_STATUS_HELD
            HoldStatus.RELEASED -> ProtoHoldStatus.HOLD_STATUS_RELEASED
            HoldStatus.CAPTURED -> ProtoHoldStatus.HOLD_STATUS_CAPTURED
        }
    }
}