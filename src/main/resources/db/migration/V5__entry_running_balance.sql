-- The account's balance right after each entry, so any page of a statement can be read directly
-- instead of adding up the whole history. It is written once, while the account is locked.
alter table entries add column balance_after_paise bigint;

-- Fill it in for entries that already exist. Their amounts don't change, so this is the one time
-- the rule against updating entries is lifted.
alter table entries disable trigger entries_are_permanent;

update entries e
set balance_after_paise = running.balance
from (select id, sum(amount_paise) over (partition by account_id order by id) as balance from entries) running
where running.id = e.id;

alter table entries enable trigger entries_are_permanent;

alter table entries alter column balance_after_paise set not null;
