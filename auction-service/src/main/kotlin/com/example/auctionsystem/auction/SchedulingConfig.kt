package com.example.auctionsystem.auction

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

// Turns on @Scheduled methods (AuctionCloser.run), unless auction.closer.enabled=false.
// Tests switch it off so a background job cannot change data while a test is checking it;
// they call AuctionCloser directly instead.
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = ["auction.closer.enabled"], havingValue = "true", matchIfMissing = true)
class SchedulingConfig