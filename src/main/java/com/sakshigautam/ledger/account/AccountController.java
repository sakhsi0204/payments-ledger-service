package com.sakshigautam.ledger.account;

import com.sakshigautam.ledger.security.CurrentClient;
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

@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {

    record CreateAccount(@NotBlank @Size(max = 100) String name) {
    }

    record AccountResponse(UUID accountId, String name, AccountStatus status, long balancePaise,
            long availablePaise, Instant createdAt) {

        static AccountResponse of(Account account) {
            return new AccountResponse(account.getId(), account.getName(), account.getStatus(),
                    account.getBalancePaise(), account.availablePaise(), account.getCreatedAt());
        }
    }

    private final AccountService accounts;

    AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    AccountResponse create(@AuthenticationPrincipal CurrentClient client, @Valid @RequestBody CreateAccount request) {
        return AccountResponse.of(accounts.create(client.id(), request.name()));
    }

    @GetMapping("/{id}")
    AccountResponse get(@PathVariable UUID id) {
        return AccountResponse.of(accounts.get(id));
    }

    @PostMapping("/{id}/freeze")
    AccountResponse freeze(@PathVariable UUID id) {
        return AccountResponse.of(accounts.freeze(id));
    }

    @PostMapping("/{id}/unfreeze")
    AccountResponse unfreeze(@PathVariable UUID id) {
        return AccountResponse.of(accounts.unfreeze(id));
    }

    @PostMapping("/{id}/close")
    AccountResponse close(@PathVariable UUID id) {
        return AccountResponse.of(accounts.close(id));
    }
}
