package com.sakshigautam.ledger.reconciliation;

import static com.sakshigautam.ledger.common.ErrorCode.FORBIDDEN;
import static com.sakshigautam.ledger.common.ErrorCode.NOT_FOUND;
import static com.sakshigautam.ledger.common.ErrorCode.UNAUTHENTICATED;

import com.sakshigautam.ledger.common.FailsWith;
import com.sakshigautam.ledger.common.LedgerException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Reconciliation")
@RestController
@RequestMapping("/api/v1/admin/reconciliation")
class ReconciliationController {

    private final ReconciliationService reconciliation;

    ReconciliationController(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Operation(summary = "Check the books now and store the report (admin)")
    @FailsWith({UNAUTHENTICATED, FORBIDDEN})
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ReconciliationReport run() {
        return reconciliation.run();
    }

    @Operation(summary = "Get the latest reconciliation report (admin)")
    @FailsWith({UNAUTHENTICATED, FORBIDDEN, NOT_FOUND})
    @GetMapping("/latest")
    ReconciliationReport latest() {
        return reconciliation.latest().orElseThrow(
                () -> new LedgerException(NOT_FOUND, "There has been no reconciliation yet"));
    }
}
