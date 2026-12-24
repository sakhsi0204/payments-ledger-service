package com.sakshigautam.ledger.idempotency;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** A finished response, kept as text so that a repeat gets exactly the same bytes. */
record StoredResponse(int status, String body) {

    static final String REPLAYED = "Idempotent-Replayed";

    /** @param replayed whether this answers a repeat, which clients can see in a header */
    ResponseEntity<String> toResponse(boolean replayed) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatusCode.valueOf(status))
                .contentType(status < 400 ? MediaType.APPLICATION_JSON : MediaType.APPLICATION_PROBLEM_JSON);
        if (replayed) {
            response.header(REPLAYED, "true");
        }
        return response.body(body);
    }
}
