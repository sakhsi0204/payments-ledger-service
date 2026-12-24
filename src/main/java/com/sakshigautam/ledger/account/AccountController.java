package com.sakshigautam.ledger.account;

import static com.sakshigautam.ledger.common.ErrorCode.ACCOUNT_NOT_ACTIVE;
import static com.sakshigautam.ledger.common.ErrorCode.BALANCE_NOT_ZERO;
import static com.sakshigautam.ledger.common.ErrorCode.CONCURRENT_UPDATE;
import static com.sakshigautam.ledger.common.ErrorCode.FORBIDDEN;
import static com.sakshigautam.ledger.common.ErrorCode.NOT_FOUND;
import static com.sakshigautam.ledger.common.ErrorCode.UNAUTHENTICATED;
import static com.sakshigautam.ledger.common.ErrorCode.VALIDATION_FAILED;

import com.sakshigautam.ledger.common.ConflictRetry;
import com.sakshigautam.ledger.common.FailsWith;
import com.sakshigautam.ledger.common.PlainText;
import com.sakshigautam.ledger.security.CurrentClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Accounts")
@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {

    record CreateAccount(@NotBlank @Size(max = 100) @PlainText String name) {
    }

    record AccountResponse(UUID accountId, String name, AccountStatus status, long balancePaise,
            long availablePaise, Instant createdAt) {

        static AccountResponse of(Account account) {
            return new AccountResponse(account.getId(), account.getName(), account.getStatus(),
                    account.getBalancePaise(), account.availablePaise(), account.getCreatedAt());
        }
    }

    private final AccountService accounts;
    private final ConflictRetry retry;

    AccountController(AccountService accounts, ConflictRetry retry) {
        this.accounts = accounts;
        this.retry = retry;
    }

    @Operation(summary = "Create an account")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED})
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    AccountResponse create(@AuthenticationPrincipal CurrentClient client, @Valid @RequestBody CreateAccount request) {
        return AccountResponse.of(accounts.create(client, request.name()));
    }

    @Operation(summary = "Get an account and its balance")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND})
    @GetMapping("/{id}")
    AccountResponse get(@AuthenticationPrincipal CurrentClient client, @PathVariable UUID id) {
        return AccountResponse.of(accounts.get(client, id));
    }

    @Operation(summary = "Freeze an account: it can't send or receive (admin)")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONCURRENT_UPDATE, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/{id}/freeze")
    AccountResponse freeze(@PathVariable UUID id) {
        return AccountResponse.of(retry.run(() -> accounts.freeze(id)));
    }

    @Operation(summary = "Unfreeze an account (admin)")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONCURRENT_UPDATE, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/{id}/unfreeze")
    AccountResponse unfreeze(@PathVariable UUID id) {
        return AccountResponse.of(retry.run(() -> accounts.unfreeze(id)));
    }

    @Operation(summary = "Close an empty account for good (admin)")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, BALANCE_NOT_ZERO, CONCURRENT_UPDATE})
    @PostMapping("/{id}/close")
    AccountResponse close(@PathVariable UUID id) {
        return AccountResponse.of(retry.run(() -> accounts.close(id)));
    }
}
