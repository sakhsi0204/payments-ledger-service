package com.sakshigautam.ledger.transfer;

import static com.sakshigautam.ledger.common.ErrorCode.ACCOUNT_NOT_ACTIVE;
import static com.sakshigautam.ledger.common.ErrorCode.FORBIDDEN;
import static com.sakshigautam.ledger.common.ErrorCode.INSUFFICIENT_FUNDS;
import static com.sakshigautam.ledger.common.ErrorCode.NOT_FOUND;
import static com.sakshigautam.ledger.common.ErrorCode.UNAUTHENTICATED;
import static com.sakshigautam.ledger.common.ErrorCode.VALIDATION_FAILED;

import com.sakshigautam.ledger.common.FailsWith;
import com.sakshigautam.ledger.common.PlainText;
import com.sakshigautam.ledger.posting.PostedTransaction;
import com.sakshigautam.ledger.security.CurrentClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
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

@Tag(name = "Transfers and deposits")
@RestController
@RequestMapping("/api/v1")
class TransferController {

    record CreateTransfer(@NotNull UUID fromAccountId, @NotNull UUID toAccountId,
            @NotNull @Positive Long amountPaise, @Size(max = 140) @PlainText String reference) {
    }

    record CreateDeposit(@NotNull UUID accountId, @NotNull @Positive Long amountPaise,
            @Size(max = 140) @PlainText String reference) {
    }

    record TransferResponse(UUID transferId, String status, long amountPaise, List<PostedTransaction.Line> entries,
            Instant createdAt) {

        static TransferResponse of(PostedTransaction posted) {
            return new TransferResponse(posted.id(), "POSTED", posted.amountPaise(), posted.lines(),
                    posted.createdAt());
        }
    }

    record DepositResponse(UUID depositId, String status, long amountPaise, List<PostedTransaction.Line> entries,
            Instant createdAt) {

        static DepositResponse of(PostedTransaction posted) {
            return new DepositResponse(posted.id(), "POSTED", posted.amountPaise(), posted.lines(),
                    posted.createdAt());
        }
    }

    private final TransferService transfers;

    TransferController(TransferService transfers) {
        this.transfers = transfers;
    }

    @Operation(summary = "Move money between two accounts")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, INSUFFICIENT_FUNDS, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    TransferResponse transfer(@AuthenticationPrincipal CurrentClient client,
            @Valid @RequestBody CreateTransfer request) {
        return TransferResponse.of(transfers.transfer(client, request.fromAccountId(), request.toAccountId(),
                request.amountPaise(), request.reference()));
    }

    @Operation(summary = "Get a transfer and its entries")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND})
    @GetMapping("/transfers/{id}")
    TransferResponse getTransfer(@AuthenticationPrincipal CurrentClient client, @PathVariable UUID id) {
        return TransferResponse.of(transfers.getTransfer(client, id));
    }

    @Operation(summary = "Add money to an account from External funding (admin)")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    DepositResponse deposit(@Valid @RequestBody CreateDeposit request) {
        return DepositResponse.of(transfers.deposit(request.accountId(), request.amountPaise(), request.reference()));
    }
}
