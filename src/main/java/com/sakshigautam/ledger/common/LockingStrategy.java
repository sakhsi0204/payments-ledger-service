package com.sakshigautam.ledger.common;

/** How two transactions that change the same account are kept apart. */
public enum LockingStrategy {
    /** The second one waits until the first has finished. */
    ROW,
    /** Neither waits; the second one to save finds that the account's version changed, and starts again. */
    OPTIMISTIC
}
