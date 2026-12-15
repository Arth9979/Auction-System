package com.example.auctionsystem.auction

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.time.Clock

@SpringBootApplication
class AuctionServiceApplication {

    // One source of "now" for the whole service, so tests could swap in a fixed clock.
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}

fun main(args: Array<String>) {
    runApplication<AuctionServiceApplication>(*args)
}