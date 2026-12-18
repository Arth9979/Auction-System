package com.example.auctionsystem.gateway

import com.example.auctionsystem.proto.wallet.v1.depositRequest
import com.example.auctionsystem.proto.wallet.v1.getBalanceRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/wallets")
class WalletController(private val grpc: GrpcClients) {

    // POST /wallets/bob/deposit   {"amountCents":1000}
    @PostMapping("/{userId}/deposit")
    fun deposit(@PathVariable userId: String, @RequestBody body: DepositBody): WalletView =
        grpc.wallets().deposit(
            depositRequest {
                this.userId = userId      // this.userId = builder field, userId = the path variable
                amountCents = body.amountCents
            },
        ).toView()

    // GET /wallets/bob
    @GetMapping("/{userId}")
    fun get(@PathVariable userId: String): WalletView =
        grpc.wallets().getBalance(getBalanceRequest { this.userId = userId }).toView()
}