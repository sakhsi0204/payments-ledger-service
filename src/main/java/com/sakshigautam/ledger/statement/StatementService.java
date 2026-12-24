package com.sakshigautam.ledger.statement;

import com.sakshigautam.ledger.account.AccountService;
import com.sakshigautam.ledger.security.CurrentClient;
import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads an account's entries, newest first, one page at a time. */
@Service
class StatementService {

    @Schema(name = "StatementLine")
    record Line(long entryId, UUID transactionId, String type, String reference, long amountPaise,
            long balanceAfterPaise, Instant createdAt) {
    }

    /** @param nextCursor where the next (older) page starts; null on the last page */
    @Schema(name = "Statement")
    record Page(List<Line> entries, Long nextCursor) {
    }

    private final AccountService accounts;
    private final JdbcClient jdbc;

    StatementService(AccountService accounts, JdbcClient jdbc) {
        this.accounts = accounts;
        this.jdbc = jdbc;
    }

    /**
     * Entry IDs only grow, and a page continues below the last ID already seen. New entries are
     * therefore always above it, and can't shift later pages the way page numbers would.
     */
    @Transactional(readOnly = true)
    Page read(CurrentClient client, UUID accountId, Long cursor, int limit, DateRange dates) {
        accounts.get(client, accountId);   // refuses unknown accounts and other clients' accounts
        List<Line> lines = jdbc.sql("""
                select e.id, e.transaction_id, t.type, t.reference, e.amount_paise, e.balance_after_paise, e.created_at
                from entries e join transactions t on t.id = e.transaction_id
                where e.account_id = :account and e.id < :cursor
                  and e.created_at >= :start and e.created_at < :end
                order by e.id desc
                limit :limit""")
                .param("account", accountId)
                .param("cursor", cursor == null ? Long.MAX_VALUE : cursor)
                .param("start", dates.start().atOffset(ZoneOffset.UTC))
                .param("end", dates.end().atOffset(ZoneOffset.UTC))
                .param("limit", limit + 1)   // one extra shows whether there is another page
                .query(StatementService::toLine)
                .list();
        if (lines.size() <= limit) {
            return new Page(lines, null);
        }
        List<Line> page = lines.subList(0, limit);
        return new Page(page, page.getLast().entryId());
    }

    private static Line toLine(ResultSet row, int number) throws SQLException {
        return new Line(row.getLong("id"), row.getObject("transaction_id", UUID.class), row.getString("type"),
                row.getString("reference"), row.getLong("amount_paise"), row.getLong("balance_after_paise"),
                row.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
