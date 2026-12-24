package com.sakshigautam.ledger.outbox;

/**
 * An event on its way out.
 *
 * @param id   the outbox row's ID. An event can arrive twice after a crash; this is how consumers notice
 * @param key  the account whose events must stay in order
 * @param json a {@link LedgerEvent} plus its eventId
 */
public record EventMessage(long id, String key, String json) {
}
