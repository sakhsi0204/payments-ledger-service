package com.sakshigautam.ledger.transfer;

import com.sakshigautam.ledger.posting.PostedTransaction;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class TransferController {

    record CreateTransfer(@NotNull UUID fromAccountId, @NotNull UUID toAccountId, long amountPaise,
            @Size(max = 140) String reference) {
    }

    record CreateDeposit(@NotNull UUID accountId, long amountPaise, @Size(max = 140) String reference) {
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

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    TransferResponse transfer(@Valid @RequestBody CreateTransfer request) {
        return TransferResponse.of(transfers.transfer(request.fromAccountId(), request.toAccountId(),
                request.amountPaise(), request.reference()));
    }

    @GetMapping("/transfers/{id}")
    TransferResponse getTransfer(@PathVariable UUID id) {
        return TransferResponse.of(transfers.getTransfer(id));
    }

    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    DepositResponse deposit(@Valid @RequestBody CreateDeposit request) {
        return DepositResponse.of(transfers.deposit(request.accountId(), request.amountPaise(), request.reference()));
    }
}
