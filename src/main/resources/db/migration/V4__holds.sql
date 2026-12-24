-- Money reserved on an account for a later payment to another account.
create table holds (
    id                      uuid        primary key,
    account_id              uuid        not null references accounts (id),
    destination_account_id  uuid        not null references accounts (id),
    amount_paise            bigint      not null,
    captured_paise          bigint      not null default 0,
    status                  text        not null default 'ACTIVE',
    expires_at              timestamptz not null,
    created_at              timestamptz not null default now(),

    constraint holds_amount_positive        check (amount_paise > 0),
    constraint holds_different_accounts     check (account_id <> destination_account_id),
    constraint holds_status_valid           check (status in ('ACTIVE', 'CAPTURED', 'RELEASED', 'EXPIRED')),
    constraint holds_captured_within_amount check (captured_paise between 0 and amount_paise),
    constraint holds_captured_matches_status check ((status = 'CAPTURED') = (captured_paise > 0))
);

-- For the expiry job, and for adding up an account's active holds.
create index holds_active_expires_at_idx on holds (expires_at) where status = 'ACTIVE';
create index holds_active_account_id_idx on holds (account_id) where status = 'ACTIVE';

-- Links each hold transaction to its hold.
alter table transactions
    add column hold_id uuid references holds (id),
    add constraint transactions_hold_matches_type
        check ((type in ('HOLD', 'CAPTURE', 'RELEASE')) = (hold_id is not null));

-- A hold is created once, and ends once: by a capture or by a release, never both.
create unique index transactions_hold_created_once on transactions (hold_id) where type = 'HOLD';
create unique index transactions_hold_ended_once on transactions (hold_id) where type in ('CAPTURE', 'RELEASE');
