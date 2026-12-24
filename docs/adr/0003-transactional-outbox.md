# 3. Publish events through a transactional outbox

**Status:** accepted

## Context

Every money movement must be announced in Kafka. The database and Kafka can't commit together, so a crash between the two leaves them disagreeing.

## Options

| Option | What goes wrong |
|---|---|
| Commit, then send to Kafka | A crash in between loses the event |
| Send to Kafka, then commit | A rollback leaves an event for money that never moved |
| Change data capture, such as Debezium | Nothing is lost, but it is one more system to run and watch |
| **Outbox table and a background worker** | An event can be sent twice |

## Decision

The event is saved in `outbox_events` in the same transaction as the entries. A worker sends unsent rows to Kafka and marks them as sent only after Kafka confirms them.

## Consequences

- An event exists exactly when the money moved. The database refuses a second event for the same movement, and reconciliation reports a missing one.
- Delivery is at least once, so every consumer has to skip duplicates by `eventId`. The notifications consumer does this in one transaction with its own work.
- Money keeps moving while Kafka is down. The events wait and are sent later.
- Events arrive a little later: p95 was 0.36 s at 500 transfers per second.
- Events with the same key are sent one at a time to keep their order, which limits one very busy account to about 130 events per second.
- The live demo has no Kafka. The same worker hands the events to listeners inside the app instead.

**Tested by** killing the app with 1,500 events not yet marked as sent, 101 of them already handled. After the restart there were exactly 1,500 notifications.
