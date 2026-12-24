package com.sakshigautam.ledger.security;

import java.util.UUID;

/** The API client making the request, as identified by its key. */
public record CurrentClient(UUID id, ClientRole role) {

    public boolean isAdmin() {
        return role == ClientRole.ADMIN;
    }
}
