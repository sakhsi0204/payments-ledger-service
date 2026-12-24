-- What the publisher needs to know about an event that could not be sent.
alter table outbox_events
    add column next_attempt_at   timestamptz not null default now(),   -- later after each failure
    add column dead_lettered_at  timestamptz,                          -- given up on: sent to the dead-letter topic
    add constraint outbox_events_sent_or_dead_lettered check (published_at is null or dead_lettered_at is null);

-- Only unsent events are indexed, so these stay small however long the history grows.
create index outbox_events_unsent_idx on outbox_events (id)
    where published_at is null and dead_lettered_at is null;
create index outbox_events_unsent_by_key_idx on outbox_events (aggregate_id, id)
    where published_at is null and dead_lettered_at is null;
