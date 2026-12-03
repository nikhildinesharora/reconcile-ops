package com.reconcileops;

import java.math.BigInteger;
import java.time.*;
import java.util.*;
import static com.reconcileops.StreamModels.*;
import com.reconcileops.StreamModels.Record;

/** Pure reconciliation of normalized records. No transport, database, or model calls. */
public final class SettlementEngine {
    private SettlementEngine() {}
    public static Report reconcile(List<Record> input, LocalDate asOf) {
        Map<String, Record> latest = new HashMap<>();
        for (Record r : input) latest.merge(r.source() + ":" + r.key(), r, (a, b) -> a.revision() >= b.revision() ? a : b);
        Map<String, List<Record>> batches = new TreeMap<>();
        Map<String, List<Record>> captures = new HashMap<>();
        Map<String, List<Record>> refunds = new HashMap<>();
        Map<String, List<Record>> unreferenced = new HashMap<>();
        for (Record r : latest.values()) {
            String batchKey = r.batchId().isBlank() ? "unreferenced:" + r.key() : r.batchId();
            batches.computeIfAbsent(batchKey, k -> new ArrayList<>()).add(r);
            if (r.source() != Source.BANK && (r.source() == Source.LEDGER || r.status().equals("SUCCEEDED"))) {
                String key = r.source() + ":" + r.paymentId();
                (r.kind() == Kind.CHARGE ? captures : refunds).computeIfAbsent(key, k -> new ArrayList<>()).add(r);
            } else if (r.source() == Source.BANK && r.batchId().isBlank()) {
                unreferenced.computeIfAbsent(r.currency() + ":" + r.amountMinor(), k -> new ArrayList<>()).add(r);
            }
        }
        List<BatchCase> results = new ArrayList<>(batches.size());
        for (var entry : batches.entrySet()) results.add(evaluate(entry.getKey(), entry.getValue(), captures, refunds, unreferenced, asOf));
        long matched = results.stream().filter(c -> c.status().equals("MATCHED")).count();
        return new Report(asOf, input.size(), latest.size(), matched, results.size() - matched, results);
    }
    private static BatchCase evaluate(String batch, List<Record> records, Map<String,List<Record>> captures,
                                     Map<String,List<Record>> refunds, Map<String,List<Record>> unreferenced, LocalDate asOf) {
        records.sort(Comparator.comparing((Record r) -> r.source().name()).thenComparing(Record::key));
        List<Break> breaks = new ArrayList<>();
        List<FieldDiff> diffs = new ArrayList<>();
        Set<String> currencies = new TreeSet<>();
        records.forEach(r -> currencies.add(r.currency()));
        if (currencies.size() != 1) {
            breaks.add(new Break("CURRENCY_MISMATCH", "currency", "One currency per batch", currencies.toString(),
                "Mixed currencies are never summed or converted."));
            return new BatchCase(batch, "MIXED", "CURRENCY_MISMATCH", null, null, null, null, null, null, "",
                List.copyOf(breaks), List.of(), List.copyOf(records), List.of());
        }
        String currency = currencies.iterator().next();
        Map<String, Record> ledger = new TreeMap<>(), processor = new TreeMap<>();
        List<Record> bank = new ArrayList<>();
        for (Record r : records) {
            switch (r.source()) {
                case LEDGER -> ledger.put(r.key(), r);
                case PROCESSOR -> processor.put(r.key(), r);
                case BANK -> bank.add(r);
            }
        }
        if (ledger.isEmpty() && processor.isEmpty()) add(breaks, "BANK_ONLY", "source", "Ledger and processor evidence", "Bank only", "A bank receipt alone cannot establish the underlying transactions.");
        Set<String> keys = new TreeSet<>(ledger.keySet()); keys.addAll(processor.keySet());
        Set<String> checked = new HashSet<>();
        for (String key : keys) {
            Record l = ledger.get(key), p = processor.get(key);
            if (l == null || p == null) {
                add(breaks, l == null ? "MISSING_LEDGER" : "AWAITING_PROCESSOR", "movement_id", key, l == null ? "No ledger entry" : "No processor event", "A missing counterpart remains open; delivery order is not treated as failure.");
            } else {
                compare(diffs, key, "payment_id", l.paymentId(), p.paymentId());
                compare(diffs, key, "kind", l.kind().name(), p.kind().name());
                compare(diffs, key, "amount_minor", Long.toString(l.amountMinor()), Long.toString(p.amountMinor()));
            }
            if (p != null && !p.status().equals("SUCCEEDED")) add(breaks, "PROCESSOR_" + p.status(), "status", "SUCCEEDED", p.status(), "Only succeeded processor movements contribute to the expected bank net.");
            for (Record r : new Record[]{l, p}) {
                if (r == null) continue;
                String paymentKey = r.source() + ":" + r.paymentId();
                if (!checked.add(paymentKey)) continue;
                List<Record> c = captures.getOrDefault(paymentKey, List.of());
                List<Record> f = refunds.getOrDefault(paymentKey, List.of());
                if (c.size() > 1) add(breaks, "DUPLICATE_CHARGE", "payment_id", "One charge in this simulation contract", r.paymentId(), "Distinct charge IDs reuse one payment ID. Replayed event IDs are deduplicated separately.");
                if (!f.isEmpty() && c.isEmpty()) add(breaks, "AWAITING_CAPTURE", "payment_id", "Original charge evidence", r.paymentId(), "A refund arrived before its original charge. No balance is inferred.");
                boolean mixed = c.stream().anyMatch(v -> !v.currency().equals(currency)) || f.stream().anyMatch(v -> !v.currency().equals(currency));
                if (mixed)
                    add(breaks, "CURRENCY_MISMATCH", "payment_id", currency, r.paymentId(), "A payment or refund crosses currencies; no FX assumption is allowed.");
                else if (!c.isEmpty() && sum(f).compareTo(sum(c)) > 0) add(breaks, "REFUND_EXCEEDS_CHARGE", "refund_minor", sum(c).toString(), sum(f).toString(), "Cumulative refunds exceed captured principal in the same source.");
            }
        }
        if (!diffs.isEmpty()) add(breaks, "MOVEMENT_MISMATCH", "movement", "Ledger equals processor", Integer.toString(diffs.size()) + " field differences", "Compare the original movement fields before trusting the settlement.");
        List<Record> succeeded = processor.values().stream().filter(r -> r.status().equals("SUCCEEDED")).toList();
        BigInteger charge = sum(succeeded.stream().filter(r -> r.kind() == Kind.CHARGE).toList());
        BigInteger refund = sum(succeeded.stream().filter(r -> r.kind() == Kind.REFUND).toList());
        BigInteger fee = succeeded.stream().map(r -> BigInteger.valueOf(r.feeMinor())).reduce(BigInteger.ZERO, BigInteger::add);
        BigInteger expected = charge.subtract(refund).subtract(fee), actual = sum(bank);
        LocalDate anchor = succeeded.stream().map(r -> r.occurredAt().atZone(ZoneOffset.UTC).toLocalDate()).max(LocalDate::compareTo).orElse(asOf);
        LocalDate due = businessDays(anchor, 2), deadline = businessDays(due, 1);
        if (bank.isEmpty()) {
            add(breaks, asOf.isAfter(deadline) ? "MISSING_SETTLEMENT" : "AWAITING_BANK", "bank_net_minor", expected.toString(), "No bank evidence", "Synthetic policy: T+2 weekdays with one additional weekday of grace; holidays are not modeled.");
        } else if (!processor.isEmpty()) {
            if (!actual.equals(expected)) add(breaks, "SETTLEMENT_VARIANCE", "bank_net_minor", expected.toString(), actual.toString(), "Bank net differs from processor charges minus refunds and explicitly reported fees. No FX spread or unreported fee is invented.");
            if (bank.stream().anyMatch(r -> {
                LocalDate date = r.occurredAt().atZone(ZoneOffset.UTC).toLocalDate();
                return date.isBefore(due) || date.isAfter(deadline) || date.isAfter(asOf);
            })) add(breaks, "TIMING_MISMATCH", "settled_on", due + " through " + deadline + ", on/before as-of", bank.stream().map(r -> r.occurredAt().toString()).toList().toString(), "Equal amounts outside the declared settlement window are not automatically matched.");
        }
        List<Record> candidates = unreferenced.getOrDefault(currency + ":" + expected, List.of()).stream().filter(r -> {
            LocalDate d = r.occurredAt().atZone(ZoneOffset.UTC).toLocalDate();
            return !d.isBefore(due) && !d.isAfter(deadline) && !d.isAfter(asOf);
        }).sorted(Comparator.comparing(Record::key)).toList();
        if (records.stream().anyMatch(r -> r.source() == Source.BANK && r.batchId().isBlank())) add(breaks, "BANK_REFERENCE_MISSING", "batch_id", "Explicit batch reference", "Blank", "Amount/time candidates are evidence for review, never automatic allocation.");
        return new BatchCase(batch, currency, breaks.isEmpty() ? "MATCHED" : breaks.get(0).code(), expected.toString(),
            actual.toString(), actual.subtract(expected).toString(), charge.toString(), refund.toString(), fee.toString(), due.toString(),
            List.copyOf(breaks), List.copyOf(diffs), List.copyOf(records), candidates);
    }
    public static LocalDate businessDays(LocalDate start, int count) {
        LocalDate result = start;
        for (int i = 0; i < count;) { result = result.plusDays(1); if (result.getDayOfWeek() != DayOfWeek.SATURDAY && result.getDayOfWeek() != DayOfWeek.SUNDAY) i++; }
        return result;
    }
    private static BigInteger sum(List<Record> records) { return records.stream().map(r -> BigInteger.valueOf(r.amountMinor())).reduce(BigInteger.ZERO, BigInteger::add); }
    private static void compare(List<FieldDiff> diffs, String key, String field, String l, String p) { if (!l.equals(p)) diffs.add(new FieldDiff(key, field, l, p)); }
    private static void add(List<Break> breaks, String code, String field, String expected, String actual, String explanation) {
        breaks.add(new Break(code, field, expected, actual, explanation));
    }
}
