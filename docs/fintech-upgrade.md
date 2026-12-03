# Evidence-first fintech upgrade

The supplied proposal was useful inspiration, not a specification to claim as
completed. We kept Java/Spring Boot and React/TypeScript instead of adding Go,
Rust, Polars, DuckDB, and Next.js for their names alone.

## Implemented

| Plain English | Technical implementation |
| --- | --- |
| A callback can arrive twice without doubling the money. | Unique source/event-ID key; canonical JSON checksum; equal replay returns the original receipt. Conflicting replay is HTTP 409 and cannot overwrite evidence. |
| "Accepted" means saved, not reconciled. | HTTP 202 after the durable inbox transaction commits. Processing is a separate explicit drain request. |
| Different event IDs may describe the same business snapshot. | Unique source/natural-key/revision; equivalent snapshots do not create another financial record. Conflicts go to REJECTED. |
| An older callback must not erase a success. | Projection uses highest declared revision, not arrival order or timestamp. Processor terminal states cannot regress; principal and identity cannot be rewritten by a revision. |
| A partial refund can arrive first. | Refund and charge are distinct movements linked by payment ID. Missing capture stays open and cumulative refunds cannot exceed successful capture principal. |
| A payout combines several payments. | Explicit batch IDs aggregate charges, partial refunds, and reported fees, then compare one or more bank receipts. |
| A plausible amount is still not a reference. | Unreferenced bank receipts become amount/date candidates only. They are never automatically allocated. |
| Missing money needs evidence, not a plausible story. | SETTLEMENT_VARIANCE shows expected/observed minor units. The engine does not infer an FX spread, fee schedule, tax, or reason absent from the records. |
| Bad events must not poison good ones. | Schema/business conflicts enter a durable rejected inbox state with error, canonical payload, attempt count, and audit event. Other valid rows in that drain can commit. |
| A retry must not erase the evidence. | Requeue only a rejected event with a mandatory note; payload stays unchanged. Invalid input remains invalid until an explicitly corrected new event is supplied. |
| We need to show what disagrees. | Batch evidence, ledger/processor field diffs, expected/observed values, original transport payloads in the inbox, and an inspectable rejected-event view. |
| Timing needs a declared policy. | Synthetic T+2 weekdays plus one weekday grace, UTC dates, no holiday calendar. Missing and future/late bank records remain breaks. |
| We need real measurements. | Opt-in pure-engine benchmark, durable inbox gauges, and Micrometer duration histograms exposed through /actuator/prometheus. |

## Contracts and endpoints

All normalized transport envelopes use `schema_version: 1`, an `event_id`, and
a JSON `payload`. These are **our synthetic contracts, not Stripe or Adyen schemas**.

```json
{
  "schema_version": 1,
  "event_id": "processor-cap-001-v2",
  "payload": {
    "movement_id": "cap-001",
    "payment_id": "pay-001",
    "kind": "CHARGE",
    "batch_id": "batch-001",
    "currency": "USD",
    "amount_minor": 10000,
    "fee_minor": 300,
    "occurred_at": "2026-11-27T12:00:00Z",
    "revision": 2,
    "status": "SUCCEEDED"
  }
}
```

- `POST /api/streams/events/ledger` or `/processor` or `/bank`: enqueue.
- `POST /api/streams/bank-csv`: multipart `file` in the sample CSV contract.
- `POST /api/streams/demo`: stage the synthetic example, idempotently.
- `POST /api/streams/drain?limit=1000`: process a bounded durable batch.
- `GET /api/streams/events`: latest 250 received events.
- `GET /api/streams/events?status=REJECTED`: latest 250 rejected events, independently
  of the general inbox window. Other valid filters: PENDING, PROCESSED.
- `GET /api/streams/queue`: counts over all inbox rows, not just the latest page.
- `GET /api/streams/settlements?asOf=2026-12-02`: reconcile currently known records.
- `POST /api/streams/events/{id}/retry`: JSON `{"note":"...10+ characters..."}`.
- `GET /api/streams/bank-sample`: fictional CSV.
- `GET /actuator/prometheus`: local-only metrics; no public exposure intended.

For ledger/processor payloads: positive integer `amount_minor` up to 10^12;
processor `fee_minor` is an explicit nonnegative integer no greater than principal.
Kind is CHARGE or REFUND. Processor state is PENDING, SUCCEEDED, or FAILED.
Every movement has a payment ID and batch ID. A single charge per payment ID is
the declared simulation rule; multi-capture processors need a different adapter.

Bank payloads use `settlement_id`, `batch_id` (may be blank), `currency`, signed
integer `net_minor`, ISO `settled_on`, positive `revision`, and optional `memo`.
The CSV additionally includes `event_id`. Currency is USD/EUR/GBP, each with two
minor-unit decimal places in this project. No conversion or zero-/three-decimal
currencies are modeled. Aggregate arithmetic uses BigInteger and aggregate JSON
amounts are strings, not lossy JavaScript numbers.

Internal payment-record corrections can have a new revision. Processor revisions
may change status, time, reported fees, or memo within the simulation contract,
but cannot change principal, payment ID, movement kind, currency, or batch.
Real corrections/refund failures require provider-specific adapters and tests.

## What the guarantees actually mean

One local database transaction encloses projection writes, inbox completion, and
audit events. An unexpected database/technical failure rolls back the drain;
pending records can be processed on a later request. Expected per-event semantic
errors become rejected rows. A workspace row lock serializes mutations; this is
not a multi-worker distributed runtime and no automatic retry scheduler exists.

This is **replay-safe database processing**, not an unqualified exactly-once claim.
Audit events are append-only through the API, not signed, WORM-backed, or immune
to direct database modification. "LEDGER" is an input source of expected payment
movements, not a double-entry journal or a replicated consensus ledger.

The projection's revision is an explicit simulation/adapter contract. It is not
derived from provider event creation times. Stripe documents that callbacks may
be duplicated and delivered out of order, and warns against ordering snapshots
by `created`. A real Stripe adapter must verify signatures and retrieve appropriate
authoritative object state rather than inventing a universal revision field.
[Stripe webhook guidance](https://docs.stripe.com/webhooks).

Explicit processor fees matter because net funds and availability timing depend
on the underlying balance activity; this prototype does not reproduce all types.
[Stripe balance transactions](https://docs.stripe.com/reports/balance-transaction-types).

Kafka transactions do not by themselves establish exactly-once effects in an
external SQL database. An eventual transport adapter must coordinate acknowledgment
with a committed inbox write and tolerate broker redelivery.
[Kafka delivery semantics](https://kafka.apache.org/41/design/design/).

## Measurement boundaries

Raw engine measurements are in `docs/benchmarks/`. Three runs and a small warmup
are useful smoke evidence, not a scientific latency study or proof across all
workload distributions. The benchmark has shuffled inputs, fixed batch sizes,
one partial refund per ten captures, explicit fees, and complete correct references.
It does not load the database or exercise invalid-event paths.

Micrometer's settlement compute timer covers the pure engine **after** normalized
records are loaded. The drain timer covers processing **after** obtaining the
workspace lock and stops **before** transaction commit. Neither is end-to-end
latency. Metrics reset on process restart except database-backed inbox gauges.

Example Prometheus query for an approximate compute p99 after enough observations:

```promql
histogram_quantile(0.99, sum(rate(reconcile_settlement_compute_seconds_bucket[5m])) by (le))
```

Do not put a p99 number on a resume based on a few demo clicks. No Grafana server
or dashboard has been deployed in this milestone. Actuator/Micrometer expose the
real meters, rather than decorative throughput counters.
[Spring Boot metrics](https://docs.spring.io/spring-boot/3.5/reference/actuator/metrics.html).

## Next proof points, in order

1. Validate the invoice workflow with the real accountant/operator using synthetic
   records. Separately ask which settlement breaks they actually investigate.
2. Run the full integration suite on PostgreSQL and add process-crash/restart,
   concurrent-producer, and recovery tests. Current tests do not establish those
   distributed guarantees.
3. Add a thin Kafka adapter only after broker/SQL replay boundaries are tested.
   Keep normalized domain rules independent of transport. No stack rewrite needed.
4. Measure end-to-end ingest-to-reconcile time, retry behavior, peak memory, and
   load-induced p95/p99 with a reproducible workload. Publish failures too.
5. Add a grounded, schema-validated explanation helper only if it beats the
   deterministic evidence view in a user test. It may cite existing records and
   propose a hypothesis; it cannot invent fees, approve matches, or change money.
6. Provider adapters, ISO 20022/NACHA parsing, holiday calendars, and Grafana are
   separate validated deliverables, not names to attach to a CSV demo.

Authentication, tenant isolation, secret management, signed ingress, secure
hosting, retention, backup/restore, and independent security review remain
prerequisites to real customer data or public deployment. No login/checkout SaaS
is needed for this local engineering proof, but security is not optional for live use.

## Truthful project description

"Built a Java payment reconciliation engine with a durable event inbox, replay
conflict detection, out-of-order revision handling, partial refunds, fee-adjusted
batch settlements, dead-letter review, and source-field diffs. A local in-memory
benchmark reconciled one million synthetic payments plus 100,000 refunds across
2.21 million records in 7.99 seconds median; ingestion and database I/O excluded."

Do not add Kafka, live Stripe integration, production adoption, immutable audit,
distributed-ledger guarantees, or end-to-end p99 until they have been implemented
and verified. Public/open-source status also requires actually publishing the repo.
