package com.sakshigautam.ledger.common;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Business limits, set under "ledger" in application.yml. */
@Validated
@ConfigurationProperties("ledger")
public record LedgerProperties(@Positive long maxTransferPaise, @Positive int holdExpiryDays) {
}
