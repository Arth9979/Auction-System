package com.example.auctionsystem.auction

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class AuctionServiceApplication

fun main(args: Array<String>) {
    runApplication<AuctionServiceApplication>(*args)
}