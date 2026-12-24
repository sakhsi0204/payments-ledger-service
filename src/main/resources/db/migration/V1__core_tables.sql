-- Core ledger tables. Amounts are whole paise (bigint), never floating point.
-- The database enforces the key rules itself, so a bug in the app can't quietly break them.

create table api_clients (
    id          uuid        primary key,
    name        text        not null,
    key_hash    text        not null,
    role        text        not null,
    rate_limit  integer     not null default 100,   -- requests per minute

    constraint api_clients_key_hash_unique    unique (key_hash),
    constraint api_clients_key_hash_is_sha256 check (key_hash ~ '^[0-9a-f]{64}$'),
    constraint api_clients_role_valid         check (role in ('CLIENT', 'ADMIN')),
    constraint api_clients_rate_limit_valid   check (rate_limit > 0)
);

create table accounts (
    id               uuid        primary key,
    owner_client_id  uuid        references api_clients (id),
    name             text        not null,
    kind             text        not null,
    status           text        not null default 'ACTIVE',
    balance_paise    bigint      not null default 0,   -- cached sum of the account's entries
    held_paise       bigint      not null default 0,   -- cached sum of its active holds
    version          bigint      not null default 0,   -- for optimistic locking
    created_at       timestamptz not null default now(),

    constraint accounts_name_not_blank       check (btrim(name) <> ''),
    constraint accounts_kind_valid           check (kind in ('CUSTOMER', 'SYSTEM')),
    constraint accounts_status_valid         check (status in ('ACTIVE', 'FROZEN', 'CLOSED')),
    constraint accounts_owner_matches_kind   check ((kind = 'CUSTOMER') = (owner_client_id is not null)),
    constraint accounts_held_not_negative    check (held_paise >= 0),
    -- Only system accounts may go below zero.
    constraint accounts_available_not_negative check (kind = 'SYSTEM' or balance_paise - held_paise >= 0),
    constraint accounts_closed_is_empty      check (status <> 'CLOSED' or balance_paise = 0)
);

create index accounts_owner_client_id_idx on accounts (owner_client_id);

create table transactions (
    id           uuid        primary key,
    type         text        not null,
    reference    text,
    reverses_id  uuid        references transactions (id),
    created_at   timestamptz not null default now(),

    constraint transactions_type_valid
        check (type in ('DEPOSIT', 'TRANSFER', 'HOLD', 'CAPTURE', 'RELEASE', 'REVERSAL')),
    constraint transactions_reversal_names_original check ((type = 'REVERSAL') = (reverses_id is not null)),
    constraint transactions_not_self_reversing      check (reverses_id <> id),
    -- A transaction can be reversed only once.
    constraint transactions_reversed_once           unique (reverses_id)
);

create table entries (
    id              bigint      generated always as identity primary key,
    transaction_id  uuid        not null references transactions (id),
    account_id      uuid        not null references accounts (id),
    amount_paise    bigint      not null,   -- negative = debit (money out), positive = credit (money in)
    created_at      timestamptz not null default now(),

    constraint entries_amount_not_zero          check (amount_paise <> 0),
    constraint entries_one_line_per_account     unique (transaction_id, account_id)
);

-- Statements read one account's entries in order.
create index entries_account_id_id_idx on entries (account_id, id);

create table outbox_events (
    id              bigint      generated always as identity primary key,
    transaction_id  uuid        not null references transactions (id),
    event_type      text        not null,
    aggregate_id    uuid        not null,   -- the account used as the Kafka key
    payload         jsonb       not null,
    created_at      timestamptz not null default now(),
    published_at    timestamptz,            -- null until sent
    attempts        integer     not null default 0,

    constraint outbox_events_type_valid
        check (event_type in ('TransferPosted', 'TransferReversed', 'DepositPosted',
                              'HoldCreated', 'HoldCaptured', 'HoldReleased')),
    constraint outbox_events_attempts_not_negative check (attempts >= 0),
    -- A money movement never has two events.
    constraint outbox_events_one_per_transaction   unique (transaction_id)
);

-- History is permanent: mistakes are fixed with a reversal, never by editing or deleting.
create function refuse_history_change() returns trigger
    language plpgsql as
$$
begin
    raise exception '% rows are permanent: % is not allowed', tg_table_name, tg_op
        using errcode = 'restrict_violation';
end;
$$;

create trigger entries_are_permanent
    before update or delete or truncate on entries
    for each statement execute function refuse_history_change();

create trigger transactions_are_permanent
    before update or delete or truncate on transactions
    for each statement execute function refuse_history_change();
