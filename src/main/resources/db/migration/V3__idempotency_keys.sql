-- Stored responses, so a repeated request gets the same answer without moving money again.
create table idempotency_keys (
    client_id        uuid        not null references api_clients (id),
    key              text        not null,
    request_hash     text        not null,   -- tells a repeat from a different request with the same key
    response_status  integer,                -- empty only while the request is still running
    response_body    text,                   -- text, not jsonb, so a repeat is identical byte for byte
    expires_at       timestamptz not null,

    primary key (client_id, key),
    constraint idempotency_keys_response_complete check ((response_status is null) = (response_body is null))
);

create index idempotency_keys_expires_at_idx on idempotency_keys (expires_at);
