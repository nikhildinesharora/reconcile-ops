# Development checkpoints

## Milestone 1: evidence-first reconciliation

Implemented: Java backend, persistent local database, migration, validated CSV
imports, rule-based matching, review actions, activity evidence, React workbench,
CSV export, synthetic fixtures, and automated tests.

Verification commands and remaining environment checks are in the README.
CI and Docker files are configuration, not a claim of a completed cloud deployment.

## Local verification: milestone 1, December 2, 2026

- Java integration tests: 37 passed; no failures, errors, or skips on H2.
- Frontend tests: 5 passed with Vitest 5.1.2.
- TypeScript checking and Vite production build: passed.
- Browser smoke workflow: passed in installed Chrome using Playwright 1.65.2.
  Viewports: 1920, 1440, 1024, 768, 390, and 320 pixels. No page exceptions or
  server-error responses during the checks. Horizontal table scrolling is
  intentional; the document itself does not overflow.
- Review checks include manual linking, persistence after page reload, undo,
  variance acceptance/reopening, invalid import rejection, exact file replay,
  filters, export, payment register, history, audit evidence, and keyboard focus.
- npm's dependency audit after updating test tooling: zero known vulnerabilities.
  This is not a security certification.
- PostgreSQL, Docker image, and GitHub Actions: configured, not executed here.
- External user test and measured business outcomes: not yet conducted.

## Milestone 2: three-way settlement and replay lab

Implemented: durable inbox and rejected-event retry, versioned source records,
processor transition checks, partial refunds, explicit fee-adjusted batch nets,
bank CSV adapter, declared weekday settlement windows, review-only missing-reference
candidates, ledger/processor field diffs, and Micrometer/Prometheus metrics.

Verification on December 2, 2026:

- 62 Java tests passed: 37 existing invoice tests and 25 stream/settlement tests.
  The opt-in benchmark test is skipped during ordinary verification.
- 7 frontend tests passed; TypeScript and production build passed.
- Independent opt-in benchmarks passed at 100,000 and 1,000,000 payments with
  exact batch-balance assertions. Raw reports are in `docs/benchmarks/`.
- Settlement browser smoke checks passed at six viewport sizes, including
  event replay, refunds, fee differences, the policy clock, rejected-event retry,
  bank CSV replay, field evidence, and live Prometheus metrics.
- Existing local invoice records were retained through the additive V2 migration
  and API restarts. This is not a process-crash/recovery or distributed-failure test.
- Still not executed: PostgreSQL, Docker, GitHub Actions, Kafka, real provider
  adapters, real-user feedback, and end-to-end load tests.

The goal remains a useful, explainable engineering project. "Production-grade",
"distributed ledger", and unqualified "exactly once" would overstate this stage.
See [the engineering scope](fintech-upgrade.md) before describing it publicly.

## Additional reference: seeded correctness corpus

Added a reproducible test corpus, independent expected-status labels, and a
report for 1,248 generated batch cases over 12 seeds. Two additional corpora
exercise the durable H2 inbox, bounded drains, and complete transport replay.
Negative-control tests check that false matches, missed cases, extra cases,
and duplicate reported cases cannot produce a passing evaluation.

This changes test coverage and evidence, not the application's matching rules,
frameworks, user data, or production-readiness status. See
[blueprint decisions](blueprint-decisions.md).

Local H2 regression run on December 2, 2026: 72 backend tests passed (8 chaos
evaluation tests, 27 stream integration tests, and 37 invoice integration tests).
The opt-in scale benchmark was intentionally skipped in this run. No frontend
code changed, and PostgreSQL/GitHub Actions were not executed locally.

## Process-recovery verification, December 6, 2026

Added the opt-in `recovery` Maven profile, two packaged-JVM HTTP restart tests,
ten configuration/database-safety checks, and a dedicated H2/PostgreSQL CI matrix.
The profile writes to `backend/target/recovery-build/`; normal development
artifacts, the existing local workspace, and running servers are not reused.

The initial local file-H2 checks reproduced acknowledged data loss: three of six
pending events remained after force-kill, and two processed events reverted to
pending in the second case. Added `WRITE_DELAY=0` to the default local datasource.
The unchanged process-recovery assertions then passed, along with 82 ordinary
backend checks (the scale benchmark remains separately skipped).

The tested boundaries are completed HTTP acknowledgements before draining and
completed drain transactions. The checks preserve event identities, raw payloads,
attempts, rejection reasons, audit history, and exact balances through a new JVM.
They do not cover database crashes, power loss, or controlled mid-transaction
interruption. See [the recovery procedure](process-recovery.md) and the actual CI
run for database-specific evidence.

## Next, driven by feedback

1. Conduct one synthetic workflow review with an accountant or operator.
2. Pick the most common missing case and add failing tests before implementing it.
3. Keep PostgreSQL parity/recovery checks passing and add isolated backup/restore verification.
4. Before any hosted or real-data use: authentication, authorization, organization
   boundaries, secrets handling, encrypted transport, retention/deletion policy,
   least-privilege database access, and independent security review.
5. Add an optional grounded explanation layer only when it solves a demonstrated
   problem. Keep allocation and approval outside model permissions.

## Learn by changing one behavior

- Trace INV-1043 from CSV record to database to candidate list to review event.
- Explain why 0.10 + 0.20 is exact here and why frontend Number is not used for it.
- Add a test that an orphan payment becomes matched when its invoice arrives.
  Compare your test with the existing integration case.
- Try the same review from two tabs; explain the revision conflict.
- Describe the difference between an accepted variance and a posted write-off.
- Inspect a failing import and prove that no partial batch was committed.

Do not describe this as a year of professional Java experience. Describe the
specific system you implemented, the tests you can explain, and what a real
tester actually observed.
