# What we kept from the additional blueprint

The supplied ReconCore blueprint is a reference, not a completed architecture or
an instruction to rename or rewrite this repository. We kept ReconcileOps and
the existing Java/Spring Boot + React/TypeScript implementation.

## Adopted now: repeatable faults with independent expected outcomes

Added a bounded, seeded correctness corpus under `backend/src/test/java`:

- `ChaosDataset`: versioned recipes, independently declared expected statuses,
  deterministic identifiers, delivery order, amounts, currencies, and seed.
- `ChaosEvaluationTest`: 12 seeds, 104 batch cases per seed, 13 recipe types,
  false-match/missed-match counts, exact status comparisons, and rejected-event
  counts. Output: `backend/target/chaos/correctness.json`.
- `StreamIntegrationTest`: two additional seeded corpora pass through the actual
  H2 inbox in bounded drains. Replaying all deliveries must leave queue counts,
  financial records, reconciliation output, and audit history unchanged.

The 13 recipes cover exact matches, partial refunds, duplicate deliveries,
out-of-order snapshots, missing processor records, missing internal records,
unexplained net differences, duplicate charges, currency mismatches, early bank
receipts, still-waiting bank receipts, invalid amounts, and principal mismatches.

These use controlled coverage, not claimed production fault frequencies. The
fees are arbitrary explicit synthetic amounts, not a hard-coded provider price.
The policy clock is December 2, 2026 and the existing weekday settlement rule
applies. A waiting bank receipt is expected to stay open, not labeled fraud.

Expected statuses are chosen by recipe **before** running the engine. Evaluation
never uses the engine's answer as its own ground-truth label. Negative controls
deliberately insert a false automatic match, change a valid-match expectation,
remove a case, add an unexpected case, and duplicate an observed case. Each must
be detected rather than yielding a reassuring score.

The stored [correctness report](evaluations/chaos-v1.json) covers 1,248 synthetic
batch cases: 384 correctly matched, 864 correctly open, 96 malformed events
rejected, zero false automatic matches, and zero missed valid matches. This is
**fixture agreement**, not a production accuracy estimate or real-data evidence.
The H2 integration scenarios are separate tests and are not included in these
pure normalizer/engine report counts.

```sh
mvn -B -ntp -f backend/pom.xml -Dtest=ChaosEvaluationTest test
mvn -B -ntp -f backend/pom.xml test
```

CI is configured to preserve this generated report for each database job, even
after a failed test when a report exists. That configuration is not evidence of
a GitHub Actions or PostgreSQL run. The generated corpus is test tooling, not a
new browser chaos panel or a million-event ingestion claim. Application data is
not populated or cleared by the pure evaluation.

## Already implemented: keep and build on

- Three input sources, exact monetary arithmetic, explicit fees and refunds.
- Event-ID replay detection, conflicting-payload preservation, source/object/
  revision identity, and out-of-order processor snapshots.
- Batch aggregation using explicit references, a declared settlement window,
  amount/date candidates for review only, and source-field diffs.
- Rejected-event review, unchanged-payload retries, API-append-only audit events,
  Prometheus meters, and an independently scoped engine benchmark.

## Deliberately not copied

| Blueprint proposal | Decision for this repository |
| --- | --- |
| Replace Java with Go, Python, or both; replace React with Next.js | No demonstrated need. Keep the working stack and independently test domain logic. |
| Hash source + transaction ID + amount as the identity | Do not let a changed amount become a second event. Keep source/event-ID identity plus a separate payload checksum; conflicting content remains a conflict. |
| Automatically match truncated references by amount and time | Keep candidates separate from authoritative allocation. Amount/time coincidence does not prove identity. |
| Use arbitrary subset-sum matching or group unrelated entries by date | Keep explicit batch boundaries. A numerically fitting combination alone is not evidence that payments belong to that payout. |
| Add a double-entry ledger by appending status changes | A status/audit log is not a debit/credit ledger. A journal would need separate posting rules, balanced entries, and currency invariants before that claim is valid. |
| Add SKIP LOCKED and claim horizontal worker scaling | First validate PostgreSQL concurrency, acknowledgment, and crash/recovery behavior. Current mutations are intentionally serialized. |
| Infer FX spreads or dispute fees from bank memo text | Keep unknown causes unknown unless backed by authoritative records. An eventual explanation helper must cite evidence and cannot approve a journal adjustment. |
| Treat model confidence as approval authority | No model call or self-reported confidence may allocate money, accept a variance, or authorize a journal entry. |
| Claim immutable audit or exactly-once distributed processing | Current guarantees are narrower: replay-safe database effects and API-append-only evidence. Direct database access can modify history. |
| Advertise 98.6% accuracy, p99 below 18 ms, or a 60-second cold start | Not measured here. Keep correctness-corpus results, engine-only timing, service latency, and deployment startup as different measurements. |

## Still the next engineering priorities

1. Get feedback on the existing synthetic workflow from the accountant/operator.
2. Execute PostgreSQL tests and add concurrent-producer, process-crash/restart,
   and recovery scenarios before introducing a transport or multi-worker claims.
3. Add a thin Kafka adapter with tested database/acknowledgment boundaries.
4. Measure ingest-to-result latency and failure behavior independently of the
   existing pure-engine benchmark. Add Grafana only for measured service data.
5. Add read-only, evidence-grounded AI explanations if user testing justifies them.

Live provider adapters, holiday calendars, accounting journal posting, secure
public hosting, ISO 20022/NACHA parsing, and real data remain separate deliverables.
No real financial data, keys, accounts, or banking access are needed for this corpus.
