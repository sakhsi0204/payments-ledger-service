package com.sakshigautam.ledger.reconciliation;

/**
 * What must be true of the books. Each query looks for violations, and returns the ID of what is wrong
 * and a description. The queries use only the tables, not the code that wrote them.
 */
enum Check {

    TRANSACTION_ENTRIES("""
            select t.id::text as id, 'has ' || count(e.id) || ' entries that sum to '
                || coalesce(sum(e.amount_paise), 0) || ' paise instead of 0' as problem
            from transactions t left join entries e on e.transaction_id = t.id
            where t.type not in ('HOLD', 'RELEASE')
            group by t.id having count(e.id) < 2 or sum(e.amount_paise) <> 0"""),

    ALL_ENTRIES("""
            select null as id, 'all entries together sum to ' || sum(amount_paise) || ' paise instead of 0' as problem
            from entries having sum(amount_paise) <> 0"""),

    ACCOUNT_BALANCE("""
            select a.id::text as id, 'balance is ' || a.balance_paise || ' paise, but its entries sum to '
                || coalesce(e.total, 0) as problem
            from accounts a
            left join (select account_id, sum(amount_paise) as total from entries group by account_id) e
                on e.account_id = a.id
            where a.balance_paise <> coalesce(e.total, 0)"""),

    HELD_AMOUNT("""
            select a.id::text as id, a.held_paise || ' paise are held, but its active holds sum to '
                || coalesce(h.total, 0) as problem
            from accounts a
            left join (select account_id, sum(amount_paise) as total from holds where status = 'ACTIVE'
                       group by account_id) h on h.account_id = a.id
            where a.held_paise <> coalesce(h.total, 0)"""),

    AVAILABLE_BALANCE("""
            select id::text as id, 'available balance is ' || (balance_paise - held_paise) || ' paise' as problem
            from accounts where kind = 'CUSTOMER' and balance_paise - held_paise < 0"""),

    MISSING_EVENT("""
            select t.id::text as id, 'has no outbox event' as problem
            from transactions t where not exists (select 1 from outbox_events o where o.transaction_id = t.id)""");

    final String violations;

    Check(String violations) {
        this.violations = violations;
    }
}
