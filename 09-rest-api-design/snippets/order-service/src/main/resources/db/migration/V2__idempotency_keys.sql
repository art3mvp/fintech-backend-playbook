-- Stored responses for POST requests carrying an Idempotency-Key header. See idempotency-keys.md.

CREATE TABLE idempotency_keys (
    -- Scope: a key is only unique per caller. Two different customers (or OAuth clients) may legitimately
    -- generate the same key; they must never see each other's stored responses.
    principal          VARCHAR(255)  NOT NULL,
    idem_key           VARCHAR(255)  NOT NULL,

    -- What the key was first used for. A replay must match on all of these or it is a misuse (422).
    http_method        VARCHAR(10)   NOT NULL,
    request_path       VARCHAR(1024) NOT NULL,
    request_hash       CHAR(64)      NOT NULL,              -- hex SHA-256 of method + path + body

    status             VARCHAR(12)   NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    locked_until       TIMESTAMPTZ,                         -- lease for IN_PROGRESS; lets a crashed request be recovered

    -- The response we replay. Only filled when status = COMPLETED.
    response_status    SMALLINT,
    response_headers   JSONB,                               -- only a whitelist: Content-Type, Location, ETag
    response_body      BYTEA,

    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    expires_at         TIMESTAMPTZ   NOT NULL,              -- retention window, e.g. created_at + 24h

    PRIMARY KEY (principal, idem_key)
);

-- Supports the purge job: DELETE expired rows in small batches.
CREATE INDEX idempotency_keys_expires_idx ON idempotency_keys (expires_at);

-- Purge, run every few minutes by a scheduler (ShedLock or a single-instance job). Batched to keep
-- transactions and WAL small; PostgreSQL has no DELETE ... LIMIT, hence the ctid sub-select.
--
-- DELETE FROM idempotency_keys
--  WHERE ctid IN (SELECT ctid FROM idempotency_keys WHERE expires_at < now() LIMIT 5000);
