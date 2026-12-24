-- Events a consumer has already handled. An event can arrive twice; the second time it is skipped.
create table processed_events (
    consumer      text        not null,
    event_id      bigint      not null,
    processed_at  timestamptz not null default now(),

    primary key (consumer, event_id)
);

-- What account holders are told. Written only by the notifications consumer.
create table notifications (
    id          bigint      generated always as identity primary key,
    event_id    bigint      not null,
    account_id  uuid        not null references accounts (id),
    message     text        not null,
    created_at  timestamptz not null default now(),

    constraint notifications_one_per_event unique (event_id)
);

create index notifications_account_id_id_idx on notifications (account_id, id);
