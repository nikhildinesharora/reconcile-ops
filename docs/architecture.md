# Architecture and decisions

This page describes the original invoice workbench. The three-way settlement
engine, durable inbox, monetary contracts, metrics, and benchmark boundaries are
documented in [the fintech upgrade](fintech-upgrade.md).

```text
React + TypeScript -> /api -> Spring Boot / Java 17
                                  |
                         CSV parser + validation
                         reconciliation rules
                         review transactions
                                  |
                          JDBC + Flyway
                           H2 / PostgreSQL
```

| Plain English | Engineering decision |
| --- | --- |
| Money must not acquire rounding errors. | Java BigDecimal, NUMERIC(18,2), decimal strings over JSON, BigInt cents for frontend arithmetic. No floating-point sums. |
| A bad file must not half-import. | Parse and validate all records, check existing IDs, then commit batch, records, and audit event in one transaction. |
| Importing twice must not double the balance. | SHA-256 batch uniqueness and business-ID comparisons. Same ID with changed fields is a conflict. |
| A matching amount is not enough evidence. | Reference/customer/currency must agree. Blank references become candidates, never automatic links. |
| A payment cannot pay two invoices accidentally. | A primary key on manual_link.payment_id, eligibility checks, and serialized workspace mutations. |
| A reviewer needs to know what changed. | Review events contain before/after case evidence, action, selected payment IDs, and the required note. |
| An old browser tab must not approve new evidence. | Optimistic revision hashes cover evidence and the current review decision. A 409 requires fresh review. |
| New receipts can invalidate an accepted difference. | Acceptance stores an evidence fingerprint. It only resolves the case while the same evidence remains. |
| The app must work without a cloud account. | Persistent local H2 default; PostgreSQL configuration and migration for the next validation stage. |

## State and review

Statuses are computed, not edited freely: MATCHED, PARTIAL, OVERPAID, AMBIGUOUS,
UNMATCHED, CUSTOMER_MISMATCH, CURRENCY_MISMATCH, and RESOLVED. Reference mismatches
take priority so invalid evidence cannot be hidden behind a coincidentally exact
valid payment total. Multiple same-reference valid payments may sum to a match.

Manual links are restricted to blank-reference receipts with matching customer
and currency. Wrong nonblank references are surfaced, not silently corrected.
A review can accept only PARTIAL or OVERPAID differences; RESOLVED remains distinct
from MATCHED. Outstanding amounts remain arithmetic balances before any ledger
adjustment, including accepted differences. Currency totals are never combined.

Writes lock the single workspace row before reading current state. Reads use
repeatable-read transactions. This is intentionally simple single-workspace
concurrency control, not an architecture for many simultaneous organizations.

## API

| Method | Route | Purpose |
| --- | --- | --- |
| GET | /api/health | Scope and connectivity check |
| GET | /api/summary | Counts and separate currency totals |
| GET | /api/cases | Invoice status, evidence, candidates, revision |
| GET | /api/payments | Receipt register and assignment |
| GET | /api/imports | Import batches |
| GET | /api/audit | Review/import/run events |
| GET | /api/templates/invoices or payments | Download synthetic sample CSV |
| POST | /api/imports/invoices or payments | Multipart file import |
| POST | /api/reconcile | Recompute evidence and record a run |
| POST | /api/cases/{id}/resolve | Revision, action, note, paymentIds |

Actions: LINK_PAYMENTS, UNLINK_PAYMENTS, ACCEPT_VARIANCE, REOPEN. There is no
API for deleting source records, moving money, or approving an AI-generated match.

## AI boundary

There is no model call in this milestone. An eventual explanation feature should
receive already-computed evidence, return schema-validated explanations with
source pointers, and have no permission to allocate money or accept variances.
Evaluate it against deterministic cases, mismatches, ambiguous receipts, and
malicious input before adding it. Do not call a rules engine an AI agent.
