# 2. Support two locking strategies, with row locking as the default

**Status:** accepted

## Context

Two transfers from the same account can both read a balance of ₹100 and both spend it. Something has to keep them apart. The best way depends on how often transfers meet on the same account, so it was measured instead of assumed.

## Options

- **Row locking:** `SELECT … FOR UPDATE` on both accounts. The second transfer waits for the first.
- **Optimistic locking:** read without a lock and save only if the account's `version` hasn't changed. On a conflict, undo everything and try again, up to 3 times.
- **`SERIALIZABLE` transactions:** PostgreSQL finds the conflicts itself. It also needs retries, and it can refuse transactions that only looked dangerous. Not built.

## Measurements

k6, 5 minutes each, on one M1 laptop. The [README](../../README.md#performance) has the full tables.

| Load | Row locking | Optimistic locking |
|---|---|---|
| 500 transfers sent per second | 496 per second, p95 114 ms | 476 per second, p95 260 ms |
| Full speed, many accounts | 652 per second | 569 per second |
| Full speed, half on one account | 404 per second, no errors | 242 per second, 27% refused after 3 retries |

Both passed the 1,000,000-transfer stress test with zero drift.

## Decision

Row locking is the default. `LEDGER_LOCKING_STRATEGY=optimistic` switches to the other one.

## Consequences

- Accounts must always be locked in ascending ID order. Otherwise two opposite transfers could wait for each other forever. A test fails if the order changes.
- Transfers on one busy account wait in line, so that account limits its own speed.
- A waiting transfer holds a database connection, so very long lines could use up the pool.
- Every integration test runs twice, once with each strategy. That doubles the time but keeps both working.
