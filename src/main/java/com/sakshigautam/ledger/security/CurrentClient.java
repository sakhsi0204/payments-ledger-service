package com.sakshigautam.ledger.security;

import java.util.UUID;

/** The API client making the request; new accounts belong to it. */
public record CurrentClient(UUID id) {
}
