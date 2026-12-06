# ReconcileOps

[![CI](https://github.com/nikhildinesharora/reconcile-ops/actions/workflows/ci.yml/badge.svg)](https://github.com/nikhildinesharora/reconcile-ops/actions/workflows/ci.yml)

A local payment reconciliation engine and workbench. The three-way settlement
lab compares internal payment records, simulated processor callbacks, and bank
CSV receipts. The original invoice workbench remains available for user testing.
Clear matches require explicit evidence; uncertainty is never an AI guess.

**Status:** first working prototype, not an accounting system or production service.
All included records are synthetic. No bank connection, money movement, customer
deployment, measured time savings, or connected LLM is claimed.

![Synthetic settlement lab showing matched batches, breaks, and source evidence](docs/assets/settlement-lab.png)

## What this release demonstrates

- A Java 17 / Spring Boot backend and React / TypeScript review workbench.
- A persistent event inbox, replay-conflict detection, validation, and explicit review evidence.
- Local H2 verification: **82 ordinary backend checks and two process-restart
  scenarios passed** on December 6, 2026; the opt-in scale benchmark is skipped
  in ordinary verification. [Recovery scope and reproduction](docs/process-recovery.md).
- A seeded synthetic correctness report and a separately scoped engine benchmark.
- Docker / PostgreSQL and GitHub Actions configuration. Check the linked CI run
  for hosted database-test results; local H2 success alone does not establish parity.

**Open-source source release, not a public financial service.** Run locally with
synthetic records only. There is no live bank integration, connected LLM,
authentication, or customer deployment. See [boundaries](#boundaries).

## The workflow

### Three-way settlement lab

Open **Settlement lab**, select **Load scenario**, then **Process inbox**. The
scenario deliberately includes out-of-order revisions, a partial refund, split
bank receipts, an unexplained net difference, a duplicate charge, a missing bank
reference, a currency mismatch, an internal/processor principal mismatch, and a
malformed event. Inspect batch evidence and the dead-letter queue.

The policy clock defaults to the fictional scenario's December 2, 2026 date.
Change it to December 8 to see a missing bank settlement become overdue. This
changes the deadline assessment of currently known evidence, not a historical
snapshot or backtest.

New implementation details: durable event inbox, source/event-ID deduplication,
conflict preservation, source/object/revision validation, explicit processor
state transitions, integer minor-unit arithmetic, batch matching, an auditable
retry flow, source-field diffs, and Prometheus metrics. See
[design and honest scope](docs/fintech-upgrade.md).

### Invoice workbench

1. Import invoice and payment CSVs. Files are validated before any records commit.
2. Match invoice reference + customer ID + currency + exact payment total.
3. Inspect partial payments, overpayments, missing references, and mismatches.
4. Link eligible unreferenced payments, undo a manual link, or explicitly accept
   a partial/overpaid variance with a review note.
5. Inspect the before/after evidence in the activity log; export filtered invoices.

The initial workspace has 12 fictional invoices and 12 fictional payments. It
includes exact matches, a split payment, missing references, a currency mismatch,
an unknown reference, and open balances. Matching amounts alone never authorize
an automatic match. Accepting a variance does not change source amounts or post
a write-off to a ledger.

## Run locally

Requirements: Java 17+, Node 22.12+, 24.x, or 26+, and Maven 3.9+. On Windows, a checksum-verified
Maven bootstrap is available if Maven is not installed.

From this repository, terminal 1:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/maven.ps1 -B -ntp -f backend/pom.xml verify
java -jar backend/target/reconcile-ops-0.1.0.jar --debug=false
```

Or with Maven already installed:

```sh
mvn -B -ntp -f backend/pom.xml verify
java -jar backend/target/reconcile-ops-0.1.0.jar --debug=false
```

Terminal 2:

```sh
cd frontend
npm ci
npm run dev
```

Open **http://127.0.0.1:5190**. The API listens on 127.0.0.1:8080; Vite proxies
`/api`. Both ports must be free. Run from the same working directory each time:
H2 stores files in `.data/` in the repository root with the commands above.
Running `mvn spring-boot:run` instead uses Maven's backend working directory and
therefore a different `.data/` workspace; do not switch launch methods mid-trial.
Demo records seed only when both invoice and payment tables are empty.
Stop each server with Ctrl+C. Do not delete `.data/` unless deliberately discarding
that local workspace. Set `SEED_DEMO=false` to disable automatic seed records.

## Tests

```sh
mvn -B -ntp -f backend/pom.xml verify
cd frontend
npm test
npm run build
```

The Java integration suite exercises imports, matching, monetary precision,
review reversals, stale decisions, audit evidence, and local request restrictions.
The frontend tests cover exact-cent formatting and safe CSV export. Browser smoke
checks are in `scripts/check_browser.py`; install `scripts/browser-requirements.txt`
in a separate virtual environment and run them with both dev servers available.
The browser script uses an installed Google Chrome browser (`channel="chrome"`).
They expect the supplied demo invoices and make reversible synthetic review actions.
Run `scripts/check_settlements.py` for the settlement lab's browser checks.

CI is configured for both H2 and PostgreSQL. Local H2 success is not evidence
that the PostgreSQL job or Docker build has run; verify those separately.

## Process-restart verification

The opt-in recovery profile builds an isolated JAR, starts it over HTTP, forcibly
terminates it after acknowledged ingestion or committed processing, then checks
the same database from a new process. Exact replay must not change balances,
event attempts, or audit history; conflicting replay must preserve the original.

```sh
mvn -B -ntp -f backend/pom.xml -Precovery -Ddebug=false verify
```

This check exposed delayed local H2 writes; the default file-H2 URL now uses
`WRITE_DELAY=0`. Tests use temporary workspaces, and the PostgreSQL variant
requires a dedicated loopback test database and generated schemas. It is not a
power-loss or database-crash test. See [reproduction, findings, and scope](docs/process-recovery.md).

## Seeded fault evaluation

The correctness harness covers **1,248 synthetic batch cases across 12 seeds**
with 13 explicitly labeled recipes. The checked report has zero false automatic
matches and zero missed valid matches, with all expected statuses and rejected
event counts agreeing. This is synthetic fixture agreement, not production accuracy.
Two additional seeded datasets exercise the real H2 inbox and replay behavior.

See the [raw correctness report](docs/evaluations/chaos-v1.json) and
[blueprint decisions](docs/blueprint-decisions.md) for recipes, negative controls,
reproduction commands, and what we intentionally did not adopt from the reference.

## Measured engine benchmark

On this Windows 11 / Java 17 machine (8 available processors), the in-memory
engine reconciled **1,000,000 synthetic payments plus 100,000 partial refunds**
across **2,210,000 normalized source records** in **7.99 seconds median** over
three runs. The workload has 10,000 correctly referenced batches and all exact
balance assertions passed. The three times were 9.71, 7.80, and 7.99 seconds.

**This excludes ingestion, normalization, Kafka, database I/O, audit writes, HTTP,
input generation, and output serialization. It is not end-to-end throughput,
production accuracy, a general worst-case bound, or a p99 latency result.**

Raw measurements, JVM/OS details, and warmup settings:
[100,000 payments](docs/benchmarks/engine-100000.json),
[1,000,000 payments](docs/benchmarks/engine-1000000.json).

```sh
mvn -B -ntp -f backend/pom.xml -Dtest=SettlementBenchmarkTest -Dreconcile.benchmark=true -Dbenchmark.transactions=1000000 test
```

The benchmark is opt-in and skipped in ordinary CI. It writes
`backend/target/benchmark/engine-only.json` and makes no absolute-time CI assertion.
The million-payment workload can use substantial memory; use 25,000 or 100,000
on smaller machines. It does not populate the application's database.

## CSV contract

Invoices:

```csv
invoice_number,customer_id,customer_name,amount,currency,due_date
INV-1001,C-101,Example Studio,1250.00,USD,2026-12-02
```

Payments:

```csv
payment_id,customer_id,invoice_number,amount,currency,paid_date
PAY-1001,C-101,INV-1001,1250.00,USD,2026-12-02
```

- UTF-8 CSV with those exact headers; order may vary. Quoting and a UTF-8 BOM work.
- Positive amounts, up to 12 integer digits and two decimal places. No floating
  point, negative payments, currency symbols, thousands separators, or exponents.
- USD, EUR, GBP only; no conversion. Dates are ISO `YYYY-MM-DD`.
- Payment invoice reference may be blank. Customer IDs must already be consistent.
- Maximum 2 MiB and 5,000 data records per file. Reported record numbers include
  the header; quoted multiline fields do not map to physical line numbers.
- Replaying identical bytes is idempotent. Identical business IDs/data in another
  file are skipped. Conflicting IDs reject the entire file; no silent overwrite.

## PostgreSQL + one-container application

With Docker installed, copy `.env.example` to `.env`, choose a local password,
then run `docker compose up --build`. Open http://127.0.0.1:8080. The image builds
the React assets into Spring Boot and uses PostgreSQL with Flyway migrations.
The database port is not published. Docker is optional and is not needed for the
H2 development workflow above. Do not expose the application port publicly.

To test a disposable PostgreSQL database directly, set `TEST_DB_URL`,
`TEST_DB_USER`, and `TEST_DB_PASSWORD` before `mvn verify`. The test suite deletes
records from its application tables; **never point TEST_DB_URL at a real workspace**.
The application itself uses `DB_URL`, `DB_USER`, and `DB_PASSWORD`.

## Boundaries

- One local workspace, one local reviewer; no authentication or tenant isolation.
- Host/origin restrictions are defense in depth, not production security.
- Activity is append-only through the application API, not tamper-proof against
  someone with database access. "Local reviewer" is not an authenticated identity.
- Original CSV bytes are hashed but not archived. Source pointers identify a
  batch/record; retain your own original synthetic files.
- The invoice workbench remains invoice-wide: no splitting one receipt between
  invoices, refunds, credit notes, fees, tax logic, FX, or accounting-system sync.
  The separate settlement lab supports simulated refunds and explicit processor
  fees, not accounting journal postings or a double-entry ledger.
- Only the pure settlement engine has a scale benchmark. CSV ingestion, the
  database, HTTP, audit writes, and the invoice matching scan are not load-tested.
- Kafka transport, Grafana dashboards, live provider integrations, NACHA/ISO 20022
  adapters, AI explanations, and distributed deployment are not implemented.
- Use synthetic data only. Do not upload financial records, personal data, bank
  details, or secrets. Real-data testing requires explicit permission and further
  security work, not merely removing names.

See [architecture](docs/architecture.md), [first user test](docs/first-user-test.md),
and [development checkpoints](docs/development.md).

MIT licensed. Public source code is not permission to expose this unauthenticated
prototype on the internet or to use it with real financial records.
