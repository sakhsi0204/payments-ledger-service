package com.sakshigautam.ledger.hold;

import static com.sakshigautam.ledger.common.ErrorCode.ACCOUNT_NOT_ACTIVE;
import static com.sakshigautam.ledger.common.ErrorCode.CONCURRENT_UPDATE;
import static com.sakshigautam.ledger.common.ErrorCode.FORBIDDEN;
import static com.sakshigautam.ledger.common.ErrorCode.HOLD_NOT_ACTIVE;
import static com.sakshigautam.ledger.common.ErrorCode.IDEMPOTENCY_KEY_REUSED;
import static com.sakshigautam.ledger.common.ErrorCode.INSUFFICIENT_FUNDS;
import static com.sakshigautam.ledger.common.ErrorCode.NOT_FOUND;
import static com.sakshigautam.ledger.common.ErrorCode.UNAUTHENTICATED;
import static com.sakshigautam.ledger.common.ErrorCode.VALIDATION_FAILED;

import com.sakshigautam.ledger.common.FailsWith;
import com.sakshigautam.ledger.common.PlainText;
import com.sakshigautam.ledger.idempotency.Idempotency;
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
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Holds")
@RestController
@RequestMapping("/api/v1/holds")
class HoldController {

    record CreateHold(@NotNull UUID accountId, @NotNull UUID destinationAccountId,
            @NotNull @Positive Long amountPaise, @Size(max = 140) @PlainText String reference) {
    }

    record CaptureHold(@Schema(description = "Leave out to capture the whole hold") @Positive Long amountPaise) {
    }

    record HoldResponse(UUID holdId, HoldStatus status, UUID accountId, UUID destinationAccountId, long amountPaise,
            long capturedPaise, Instant expiresAt, Instant createdAt) {

        static HoldResponse of(Hold hold) {
            return new HoldResponse(hold.getId(), hold.getStatus(), hold.getAccountId(),
                    hold.getDestinationAccountId(), hold.getAmountPaise(), hold.getCapturedPaise(),
                    hold.getExpiresAt(), hold.getCreatedAt());
        }
    }

    private final HoldService holds;
    private final Idempotency idempotency;

    HoldController(HoldService holds, Idempotency idempotency) {
        this.holds = holds;
        this.idempotency = idempotency;
    }

    @Operation(summary = "Reserve money for a later payment to another account")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, IDEMPOTENCY_KEY_REUSED,
            CONCURRENT_UPDATE, INSUFFICIENT_FUNDS, ACCOUNT_NOT_ACTIVE})
    @PostMapping
    @ApiResponse(responseCode = "201", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    ResponseEntity<String> create(@AuthenticationPrincipal CurrentClient client,
            @RequestHeader(Idempotency.HEADER) String idempotencyKey, @Valid @RequestBody CreateHold request) {
        return idempotency.run(client.id(), idempotencyKey, "POST /holds", request,
                () -> HoldResponse.of(holds.create(client, request.accountId(), request.destinationAccountId(),
                        request.amountPaise(), request.reference())));
    }

    @Operation(summary = "Charge all or part of a hold; the rest is released")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, IDEMPOTENCY_KEY_REUSED,
            CONCURRENT_UPDATE, HOLD_NOT_ACTIVE, ACCOUNT_NOT_ACTIVE})
    @PostMapping("/{id}/capture")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    ResponseEntity<String> capture(@AuthenticationPrincipal CurrentClient client, @PathVariable UUID id,
            @RequestHeader(Idempotency.HEADER) String idempotencyKey,
            @Valid @RequestBody(required = false) CaptureHold request) {
        Long amountPaise = request == null ? null : request.amountPaise();
        return idempotency.run(client.id(), idempotencyKey, "POST /holds/" + id + "/capture",
                new CaptureHold(amountPaise), HttpStatus.OK,
                () -> HoldResponse.of(holds.capture(client, id, amountPaise)));
    }

    @Operation(summary = "Cancel a hold")
    @FailsWith({VALIDATION_FAILED, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, IDEMPOTENCY_KEY_REUSED,
            CONCURRENT_UPDATE, HOLD_NOT_ACTIVE})
    @PostMapping("/{id}/release")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = HoldResponse.class)))
    ResponseEntity<String> release(@AuthenticationPrincipal CurrentClient client, @PathVariable UUID id,
            @RequestHeader(Idempotency.HEADER) String idempotencyKey) {
        return idempotency.run(client.id(), idempotencyKey, "POST /holds/" + id + "/release", "", HttpStatus.OK,
                () -> HoldResponse.of(holds.release(client, id)));
    }
}
