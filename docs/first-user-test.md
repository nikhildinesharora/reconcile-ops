# First user test: accountant or business operator

Status: not yet conducted. The project owner can reach a potential tester; no
testimonial, adoption, saved time, or recovered revenue has been measured.

## Invite

"I'm building a small tool for matching invoices to payments and reviewing the
ones that don't line up. Could I show you a 15-minute demo and hear how you handle
this today? It uses made-up records, so I don't need any financial data from you."

## Understand the problem first

1. Walk me through the last time you matched receipts against invoices.
2. Which exports/tools do you use? Which identifiers are reliable?
3. What usually needs manual investigation: splits, fees, missing references,
   duplicate entries, credits, or something else?
4. Who is allowed to accept a difference, and what evidence must they retain?
5. What would make you distrust a suggested match?

## Three tasks with synthetic records

Do not explain each click first. Observe what they expect to do.

1. Find why INV-1042 is not matched; inspect its receipt and remaining balance.
2. Resolve the missing reference on INV-1043 using PAY-8003 and a note. Ask what
   external evidence they would require before doing this with real records.
3. Explain why INV-1046 stays open even though there is a receipt for 920.

Also show a rejected invalid import and the activity entry for a reversed action.
Ask whether accepting a variance without posting a ledger write-off is clear.

## Record, do not assume

| Observation | Result |
| --- | --- |
| Tester role and consent to take notes | Not collected |
| Current tools and frequency | Not collected |
| Task completion without help | Not measured |
| Time for each task | Not measured |
| Misleading labels or missing evidence | Not collected |
| Most valuable missing workflow | Not collected |
| Willingness to test the next synthetic version | Not asked |

Measure task time only with explicit agreement. Do not compare it to an invented
baseline or treat one synthetic session as proof of production accuracy.

## Decision after the session

Continue only if this is a recurring problem and the tester wants another trial.
Choose one frequent missing case for the next iteration. If their pain is instead
collecting remittance information or exporting from accounting software, change
the scope before adding an LLM, more cloud services, or a larger interface.

No real data in this prototype. Do not request bank credentials, account numbers,
client records, or company exports. Any future redacted sample requires explicit
authorization, agreed handling/deletion rules, and a security review first.
