package com.sakshigautam.ledger.notification;

import java.math.BigDecimal;
import java.util.UUID;

/** Whom to tell about an event, and what. */
record Notification(UUID accountId, String message) {

    /** Money that moved: tell whoever received it. Money put on hold or freed: tell its owner. */
    static Notification about(IncomingEvent event) {
        UUID first = event.accountIds().getFirst();   // the money leaves this account, or is held in it
        UUID second = event.accountIds().getLast();
        String amount = rupees(event.amountPaise());
        return switch (event.type()) {
            case DepositPosted -> new Notification(second, amount + " was added to your account");
            case TransferPosted -> new Notification(second, "You received " + amount);
            case TransferReversed -> new Notification(second, amount + " came back to you: a transfer was reversed");
            case HoldCaptured -> new Notification(second, "You received " + amount + " from a hold");
            case HoldCreated -> new Notification(first, amount + " is now on hold");
            case HoldReleased -> new Notification(first, amount + " is no longer on hold");
        };
    }

    /** Indian digit groups: 123456789 paise is ₹12,34,567.89. */
    static String rupees(long paise) {
        return "₹" + BigDecimal.valueOf(paise, 2).toPlainString()
                .replaceAll("(\\d)(?=(\\d\\d)*\\d{3}\\.)", "$1,");
    }
}
