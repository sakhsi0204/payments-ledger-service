-- Money enters the ledger from this account, so it is the one that goes negative.
-- The fixed ID lets the app find it without a lookup by name.
insert into accounts (id, name, kind)
values ('00000000-0000-0000-0000-000000000001', 'External funding', 'SYSTEM');

-- There is only ever one system account.
create unique index accounts_single_system_account on accounts (kind) where kind = 'SYSTEM';
