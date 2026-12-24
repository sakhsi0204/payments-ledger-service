package com.sakshigautam.ledger.outbox;

/** Event names as consumers see them. */
public enum EventType {
    TransferPosted, TransferReversed, DepositPosted, HoldCreated, HoldCaptured, HoldReleased
}
