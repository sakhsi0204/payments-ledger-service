package com.sakshigautam.ledger.common;

/** A request the ledger refuses. Thrown inside a transaction, it undoes everything done so far. */
public class LedgerException extends RuntimeException {

    private final ErrorCode code;

    public LedgerException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
