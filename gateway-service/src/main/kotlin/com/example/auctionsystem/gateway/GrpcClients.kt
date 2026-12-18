package com.example.auctionsystem.gateway

import com.example.auctionsystem.proto.auction.v1.AuctionServiceGrpc
import com.example.auctionsystem.proto.auction.v1.AuctionServiceGrpcKt
import com.example.auctionsystem.proto.wallet.v1.WalletServiceGrpc
import org.springframework.beans.factory.annotation.Value
import org.springframework.grpc.client.GrpcChannelFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.concurrent.TimeUnit

// The gateway's connections to the two backend services.
@Component
class GrpcClients(
    channels: GrpcChannelFactory,
    @Value("\${gateway.grpc-deadline}") private val deadline: Duration,
) {
    // One channel (one HTTP/2 connection) per backend, shared by every request.
    private val auctionChannel = channels.createChannel("auction")
    private val auctionStub = AuctionServiceGrpc.newBlockingStub(auctionChannel)
    private val walletStub = WalletServiceGrpc.newBlockingStub(channels.createChannel("wallet"))

    // For WatchAuction only: the coroutine stub returns a Flow, which Spring can stream as SSE.
    // Same channel as the blocking stub. No deadline: a watch is meant to stay open.
    val auctionWatcher = AuctionServiceGrpcKt.AuctionServiceCoroutineStub(auctionChannel)

    // Deadlines are points in time, so a fresh one is set on every call (as in GrpcWalletClient).
    fun auctions(): AuctionServiceGrpc.AuctionServiceBlockingStub =
        auctionStub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)

    fun wallets(): WalletServiceGrpc.WalletServiceBlockingStub =
        walletStub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
}