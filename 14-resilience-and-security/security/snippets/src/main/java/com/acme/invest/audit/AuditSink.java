package com.acme.invest.audit;

/**
 * Where audit records go. Requirements, in priority order:
 *  1. Not lost: for state-changing actions, write the audit row in the SAME DB transaction as the business change
 *     (an audit outbox), then ship it asynchronously. A fire-and-forget log line can be dropped.
 *  2. Append-only and tamper-evident: the service's DB role has INSERT but no UPDATE/DELETE on the audit table;
 *     shipped copies land in a separate account (e.g. S3 with Object Lock in compliance mode), and each record
 *     can carry the hash of the previous one so gaps or edits are detectable.
 *  3. Separately access-controlled: engineers who can read app logs should not be able to edit audit records.
 */
public interface AuditSink {
    void append(AuditEvent event);
}
