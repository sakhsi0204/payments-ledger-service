-- One row per check of the books. A run only reports; it never corrects anything.
create table reconciliation_runs (
    id                bigint      generated always as identity primary key,
    started_at        timestamptz not null,
    finished_at       timestamptz not null,
    accounts_checked  bigint      not null,
    mismatches        bigint      not null,
    details           jsonb       not null,   -- the first mismatches of each check

    constraint reconciliation_runs_mismatches_not_negative check (mismatches >= 0)
);
