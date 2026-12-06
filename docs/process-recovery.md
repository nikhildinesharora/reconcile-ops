# Application-process recovery and replay

This check runs the packaged Spring Boot application as separate Java processes
and uses its real HTTP API. It does not substitute a Spring test context or an
in-memory mock for an application restart.

## The problem found

The initial Windows / file-H2 run on December 6, 2026 failed both recovery checks:

- Six events had received HTTP 202 and were visible as pending. After force-kill
  and restart, only three remained.
- Five valid events and one malformed event had completed processing. After
  force-kill and restart, two events had reverted to pending.

The local H2 connection used its default delayed-write behavior. A successful
transaction and HTTP response were not enough evidence that the last changes
would survive this process termination. The default local URL now includes
`WRITE_DELAY=0`; the regression suite also checks that this setting remains in
the application configuration. A custom H2 `DB_URL` must set its own write policy.

Reference: [H2 SET WRITE_DELAY](https://www.h2database.com/html/commands.html#set_write_delay).
This setting is not a claim of protection against storage failure or power loss.

## Two independently asserted boundaries

| Boundary | Before termination | After a new process starts |
| --- | --- | --- |
| Acknowledged, not yet drained | Six HTTP-acknowledged pending events, original payloads and audit entries | Same event IDs, payloads, pending states, attempts, and audit entries; exact replay adds nothing; drain produces five records and one rejected event |
| Processing committed | One matched batch with a partial refund and fee, one malformed event in the rejected queue | Same report, source evidence, audit entries, attempts, and rejection reason; replay adds no money and a conflicting payload gets HTTP 409 |

The expected arithmetic is declared by the test: a 10,000-minor-unit charge,
2,000 refund, and 300 explicit fee produce a 7,700 bank net and zero variance.
The second scenario also submits new transport IDs carrying the same business
revisions. Those deliveries can be accepted and audited, but the normalized
records and money must stay unchanged.

Both boundaries use `Process.destroyForcibly()` and wait for the first child to
exit. The next child has a different PID, uses the same database, and starts
without demo seeding. The test then reads and writes over HTTP again.

## Reproduce with isolated file H2

```sh
mvn -B -ntp -f backend/pom.xml -Precovery -Ddebug=false verify
```

On Windows without an installed Maven:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/maven.ps1 -B -ntp -f backend/pom.xml -Precovery -Ddebug=false verify
```

The profile uses `backend/target/recovery-build/`, so it does not need to replace
the ordinary development server's JAR. Each test gets a temporary working
directory and the application's default file-H2 configuration. It never opens
the repository's existing `.data` workspace or stops its running server.

## Reproduce with disposable PostgreSQL

Create a **disposable loopback PostgreSQL database named
`reconcile_recovery_test`**. Set `RECOVERY_DB_URL`, `RECOVERY_DB_USER`, and
`RECOVERY_DB_PASSWORD` for that test database only, then run the same Maven
command. For example, the URL can be:

```text
jdbc:postgresql://127.0.0.1:5432/reconcile_recovery_test
```

The harness rejects remote hosts, other database names, embedded credentials,
query options, and fragments. It creates a randomly named `recovery_<uuid>`
schema per test and drops only that generated schema after the child processes
have terminated. Existing application tables and the default schema are not
cleaned or reused. Database-safety tests exercise the rejected URL forms.

GitHub Actions runs the profile with file H2 and PostgreSQL 16, separately from
the existing ordinary integration-test matrix.

## Evidence and limits

Each successful scenario emits `evidence.json` with its boundary, database type,
child PIDs, queue counts, settlement report, and explicit scope. Child logs and
Failsafe reports are retained under `backend/target/recovery-build/`. CI uploads
these as `process-recovery-h2` and `process-recovery-postgres` artifacts; inspect
the actual run before citing a passing database result.

These checks terminate the **application**, after completed HTTP responses.
They do not kill PostgreSQL, interrupt a transaction at a controlled instruction,
simulate lost acknowledgements, test disk/power failure, prove high availability,
or establish distributed exactly-once processing. The passing fixture is not a
production accuracy or throughput measurement.

## Explain it without jargon

"The app said it had saved a payment event. I killed the app and checked whether
it was still there when a new process started. Then I sent the same event again
and checked that the balance did not increase. This exposed a delayed-write
setting in the local database, which we fixed and covered with regression tests."

The important distinction: the business match is computed from stored evidence;
replaying a transport message must not manufacture another financial movement.
