package com.sakshigautam.ledger.transfer;

import static com.sakshigautam.ledger.common.ErrorCode.ACCOUNT_NOT_ACTIVE;
import static com.sakshigautam.ledger.common.ErrorCode.ALREADY_REVERSED;
import static com.sakshigautam.ledger.common.ErrorCode.CONCURRENT_UPDATE;
import static com.sakshigautam.ledger.common.ErrorCode.FORBIDDEN;
import static com.sakshigautam.ledger.common.ErrorCode.IDEMPOTENCY_KEY_REUSED;
import static com.sakshigautam.ledger.common.ErrorCode.INSUFFICIENT_FUNDS;
import static com.sakshigautam.ledger.common.ErrorCode.NOT_FOUND;
import static com.sakshigautam.ledger.common.ErrorCode.UNAUTHENTICATED;
import static com.sakshigautam.ledger.common.ErrorCode.VALIDATION_FAILED;

import com.sakshigautam.ledger.common.FailsWith;
import com.sakshigautam.ledger.common.PlainText;
import com.sakshigautam.ledger.idempotency.Idempotency;
import com.sakshigautam.ledger.posting.PostedTransaction;
import com.sakshigautam.ledger.security.CurrentClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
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

    record ReverseTransfer(@Size(max = 140) @PlainText String reference) {
    }

    record TransferResponse(UUID transferId, String status, long amountPaise, List<PostedTransaction.Line> entries,
            Instant createdAt) {

        static TransferResponse of(PostedTransaction posted, boolean reversed) {
            return new TransferResponse(posted.id(), reversed ? "REVERSED" : "POSTED", posted.amountPaise(), posted.lines(),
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

    record ReversalResponse(UUID reversalId, UUID transferId, String status, long amountPaise,
            List<PostedTransaction.Line> entries, Instant createdAt) {

        static ReversalResponse of(PostedTransaction posted, UUID transferId) {
            return new ReversalResponse(posted.id(), transferId, "POSTED", posted.amountPaise(), posted.lines(),
                    posted.createdAt());
        }
    }

    private final TransferService transfers;
    private final Idempotency idempotency;
    private final TransferMetrics metrics;

    TransferController(TransferService transfers, Idempotency idempotency, TransferMetrics metrics) {
        this.metrics = metrics;
        this.transfers = transfers;
        this.idempotency = idempotency;
    }

    @Operation(summary = "Move money between two accounts")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, IDEMPOTENCY_KEY_REUSED,
            CONCURRENT_UPDATE, INSUFFICIENT_FUNDS, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/transfers")
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = TransferResponse.class)))
    ResponseEntity<String> transfer(@AuthenticationPrincipal CurrentClient client,
            @RequestHeader(Idempotency.HEADER) String idempotencyKey, @Valid @RequestBody CreateTransfer request) {
        return metrics.record(() -> idempotency.run(client.id(), idempotencyKey, "POST /transfers", request,
                () -> TransferResponse.of(transfers.transfer(client, request.fromAccountId(), request.toAccountId(),
                        request.amountPaise(), request.reference()), false)));
    }

    @Operation(summary = "Get a transfer and its entries")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND})
    @GetMapping("/transfers/{id}")
    TransferResponse getTransfer(@AuthenticationPrincipal CurrentClient client, @PathVariable UUID id) {
        return TransferResponse.of(transfers.getTransfer(client, id), transfers.isReversed(id));
    }

    @Operation(summary = "Undo a transfer once by sending the money back (admin)")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, IDEMPOTENCY_KEY_REUSED, ALREADY_REVERSED,
            CONCURRENT_UPDATE, INSUFFICIENT_FUNDS, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/transfers/{id}/reverse")
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = ReversalResponse.class)))
    ResponseEntity<String> reverse(@AuthenticationPrincipal CurrentClient client, @PathVariable UUID id,
            @RequestHeader(Idempotency.HEADER) String idempotencyKey,
            @Valid @RequestBody(required = false) ReverseTransfer request) {
        String reference = request == null ? null : request.reference();
        return idempotency.run(client.id(), idempotencyKey, "POST /transfers/" + id + "/reverse",
                new ReverseTransfer(reference), () -> ReversalResponse.of(transfers.reverse(id, reference), id));
    }

    @Operation(summary = "Add money to an account from External funding (admin)")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, IDEMPOTENCY_KEY_REUSED,
            CONCURRENT_UPDATE, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/deposits")
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = DepositResponse.class)))
    ResponseEntity<String> deposit(@AuthenticationPrincipal CurrentClient client,
            @RequestHeader(Idempotency.HEADER) String idempotencyKey, @Valid @RequestBody CreateDeposit request) {
        return idempotency.run(client.id(), idempotencyKey, "POST /deposits", request,
                () -> DepositResponse.of(transfers.deposit(request.accountId(), request.amountPaise(),
                        request.reference())));
    }
}
