# ADR-016: Team Invitations and Lease-Based Transactional Email Outbox

| Field | Value |
|---|---|
| **Status** | Accepted (R1B Scope) |
| **Date** | 2026-12-05 |
| **Authoritative Reference** | [ENGINEERING_BLUEPRINT.md §9](../ENGINEERING_BLUEPRINT.md#9-invitations-and-outbox) |

---

## Context

Currently `OrganizationMembershipController` adds existing users strictly by `userId` UUID and `OrganizationMemberResponse` omits email and `full_name`. Growing multi-warehouse teams require email-based invitations with role assignment, resend/revocation controls, and reliable asynchronous email delivery without holding PostgreSQL connections/locks open during external SMTP I/O.

---

## Decision

1. **Decoupled Schemas & Atomic Enqueue:**
   - `organization_invitations` (`PENDING`, `ACCEPTED`, `REVOKED`, `EXPIRED`) stores SHA-256 `token_hash` (256-bit `SecureRandom` secret), `normalized_email`, `role`, `generation INT NOT NULL DEFAULT 1`, `expires_at` (`NOW() + 7 days`), and partial unique index `UNIQUE (organization_id, normalized_email) WHERE status = 'PENDING'`.
   - Creating or resending an invitation inserts/updates `organization_invitations` and inserts an `email_outbox` row (`status = 'PENDING'`, `invitation_generation`) inside the same ACID database transaction.
2. **Short-Transaction Lease Worker & External I/O Isolation:**
   - `EmailOutboxWorker` (`@Profile("!test")`, `ContextClosedEvent` graceful shutdown) runs three isolated phases:
     1. **Claim & Lease (`Tx 1`):** `SELECT id FROM email_outbox WHERE (status IN ('PENDING','FAILED_RETRY') AND next_attempt_at <= NOW()) OR (status = 'PROCESSING' AND locked_until < NOW()) ORDER BY next_attempt_at ASC LIMIT :batch FOR UPDATE SKIP LOCKED`; sets `status = 'PROCESSING'`, `claim_token = :uuid`, `locked_until = NOW() + INTERVAL '120 seconds'`, and commits immediately.
     2. **External Send (No DB Tx):** Checks pre-send state, then invokes `EmailSender` adapter (`LoggingEmailSender` / local **Mailpit** SMTP in dev, provider-independent `SmtpEmailSender` in prod, `10s` timeouts) outside any transaction.
     3. **Fenced Ack (`Tx 2`):** Updates strictly `WHERE id = :id AND status = 'PROCESSING' AND claim_token = :claimToken` to `SENT`, `FAILED_RETRY` (bounded exponential backoff `1m, 5m, 15m, 60m` + jitter, `max_attempts = 5`), or `DEAD_LETTER`.
3. **Stale-Token Guard, RFC Error Classification & Independent State:**
   - Resend increments `invitation.generation`, rotates `token_hash`, updates un-processed older-generation outbox rows to `SUPERSEDED`, and verifies `outbox.invitation_generation == invitation.generation` immediately before send.
   - **Honest Race Disclosure:** Delivery is strictly **at-least-once**. A concurrent Resend/Revoke during external SMTP handoff cannot recall an already-accepted email (`250 OK`); however, its stale token immediately fails `acceptInvitation` (`404`/`410`) because `token_hash` was rotated or `status = 'REVOKED'`.
   - **Retry Classification:** Network timeouts, SMTP `4xx` (`421`, `450`, `451`, `452`) / `4.x.x` enhanced codes, and REST adapter `429`/`5xx` retry; permanent `5xx` (`550 5.1.1`, `551`–`554` with `5.x.x` enhanced status) transition immediately to `DEAD_LETTER` unless mapped to an explicit provider transient limit.
   - Invitation status stays independent of `email_outbox` status: delivery `DEAD_LETTER` surfaces UI alerts/Resend without mutating invitation validity.
   - **Idempotency PII Tier (`ADR-007` Amended):** Invitation `POST` commands retain cached JSON responses for `24 hours` and compact tombstones for `30 days` to minimize invitee email retention in `idempotency_records`.

---

## Consequences

- **Benefits:** Zero HikariCP pool starvation during slow SMTP calls; horizontal worker safety via `SKIP LOCKED` + lease fencing; full dev verifiability via Mailpit.
- **Trade-offs:** Possible rare duplicate delivery on worker crash between SMTP `250 OK` and ack `Tx 2`, mitigated safely by idempotent `PENDING → ACCEPTED` lock (`FOR UPDATE`).
