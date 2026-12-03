package com.reconcileops;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import static com.reconcileops.Models.*;

@Service
public class ReconciliationService {
    private final WorkspaceStore store;
    public ReconciliationService(WorkspaceStore store) { this.store = store; }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public List<CaseView> cases() { return buildCases(); }
    private List<CaseView> buildCases() {
        List<Invoice> invoices = store.invoices();
        List<Payment> payments = store.payments();
        Map<String, String> links = store.links();
        Map<String, Accepted> accepted = store.accepted();
        Map<String, Invoice> byNumber = invoices.stream().collect(Collectors.toMap(Invoice::invoiceNumber, Function.identity()));
        return invoices.stream().map(i -> {
            List<Payment> referenced = payments.stream().filter(p -> p.invoiceNumber().equals(i.invoiceNumber())
                || i.id().equals(links.get(p.id()))).toList();
            List<Payment> payable = referenced.stream().filter(p -> p.customerId().equals(i.customerId())
                && p.currency().equals(i.currency())).toList();
            BigDecimal paid = payable.stream().map(Payment::amount).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
            List<Payment> candidates = payments.stream().filter(p -> p.invoiceNumber().isBlank() && !links.containsKey(p.id())
                && p.customerId().equals(i.customerId()) && p.currency().equals(i.currency())).toList();
            String status;
            String reason;
            if (referenced.stream().anyMatch(p -> !p.customerId().equals(i.customerId()))) {
                status = "CUSTOMER_MISMATCH"; reason = "A referenced payment belongs to another customer and is excluded from the paid total.";
            } else if (referenced.stream().anyMatch(p -> !p.currency().equals(i.currency()))) {
                status = "CURRENCY_MISMATCH"; reason = "A referenced payment uses another currency. No exchange rate or currency conversion is assumed.";
            } else if (paid.compareTo(i.amount()) == 0) {
                status = "MATCHED"; reason = "Invoice reference, customer, currency, and the payment total agree exactly.";
            } else if (paid.compareTo(i.amount()) > 0) {
                status = "OVERPAID"; reason = "Referenced payments exceed the invoice amount. Review before accepting the difference.";
            } else if (!candidates.isEmpty()) {
                status = "AMBIGUOUS"; reason = "Unreferenced payments share this customer and currency. A reviewer must decide whether to link them.";
            } else if (paid.signum() > 0) {
                status = "PARTIAL"; reason = "Referenced payments cover only part of this invoice. No write-off is assumed.";
            } else {
                status = "UNMATCHED"; reason = "No payment with a matching invoice reference, customer, and currency was found.";
            }
            List<PaymentView> evidence = referenced.stream().map(p -> view(p, byNumber, links)).toList();
            List<PaymentView> options = candidates.stream().map(p -> view(p, byNumber, links)).toList();
            // Bind review decisions to the exact evidence; changed or newly linked payments invalidate stale approval.
            String fingerprint = fingerprint(i, evidence, options);
            Accepted approval = accepted.get(i.id());
            String revision = CsvImportService.digest(store.json(List.of(fingerprint, approval == null ? "unreviewed" : approval)).getBytes(StandardCharsets.UTF_8));
            String note = "";
            if (approval != null && approval.fingerprint().equals(fingerprint) && Set.of("PARTIAL", "OVERPAID").contains(status)) {
                status = "RESOLVED";
                note = approval.note();
                reason = "A local reviewer accepted this variance. Original invoice and payment amounts have not been changed.";
            }
            return new CaseView(i.id(), i.invoiceNumber(), i.customerId(), i.customerName(), money(i.amount()), i.currency(),
                i.dueDate().toString(), money(paid), money(paid.subtract(i.amount())), status, reason, revision, evidence, options,
                note, i.importId(), i.sourceRow());
        }).toList();
    }
    private PaymentView view(Payment p, Map<String, Invoice> invoices, Map<String,String> links) {
        Invoice referenced = invoices.get(p.invoiceNumber());
        String assigned = links.get(p.id());
        if (assigned == null && referenced != null && p.customerId().equals(referenced.customerId()) && p.currency().equals(referenced.currency())) assigned = referenced.id();
        return new PaymentView(p.id(), p.paymentNumber(), p.customerId(), p.invoiceNumber(), money(p.amount()), p.currency(),
            p.paidDate().toString(), assigned, links.containsKey(p.id()), p.importId(), p.sourceRow());
    }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public List<PaymentView> payments() {
        var invoices = store.invoices().stream().collect(Collectors.toMap(Invoice::invoiceNumber, Function.identity()));
        var links = store.links();
        return store.payments().stream().map(p -> view(p, invoices, links)).toList();
    }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Summary summary() {
        List<CaseView> cases = buildCases();
        List<PaymentView> payments = payments();
        Set<String> currencies = new TreeSet<>();
        cases.forEach(c -> currencies.add(c.currency()));
        payments.forEach(p -> currencies.add(p.currency()));
        List<CurrencyTotal> totals = currencies.stream().map(currency -> new CurrencyTotal(currency,
            money(cases.stream().filter(c -> c.currency().equals(currency)).map(c -> new BigDecimal(c.amount())).reduce(BigDecimal.ZERO, BigDecimal::add)),
            money(payments.stream().filter(p -> p.currency().equals(currency)).map(p -> new BigDecimal(p.amount())).reduce(BigDecimal.ZERO, BigDecimal::add)),
            money(cases.stream().filter(c -> c.currency().equals(currency)).map(c -> new BigDecimal(c.difference()).negate().max(BigDecimal.ZERO)).reduce(BigDecimal.ZERO, BigDecimal::add)))).toList();
        long matched = cases.stream().filter(c -> c.status().equals("MATCHED")).count();
        long resolved = cases.stream().filter(c -> c.status().equals("RESOLVED")).count();
        return new Summary(cases.size(), payments.size(), matched, cases.size()-matched-resolved, resolved,
            payments.stream().filter(p -> p.assignedInvoiceId() == null).count(), totals, "LOCAL_PROTOTYPE");
    }
    @Transactional
    public Summary reconcile() {
        store.lock();
        Summary result = summary();
        store.audit("RECONCILIATION_RUN", "workspace", "Recomputed invoice and payment evidence", result);
        return result;
    }
    @Transactional
    public CaseView resolve(String invoiceId, Resolution request) {
        store.lock();
        CaseView before = buildCases().stream().filter(c -> c.id().equals(invoiceId)).findFirst()
            .orElseThrow(() -> new ApiException(404, "Invoice was not found."));
        if (!before.revision().equals(request.revision())) throw new ApiException(409, "Evidence changed. Refresh this invoice and review the latest records.");
        String note = request.note() == null ? "" : request.note().strip();
        if (note.length() < 10 || note.length() > 1000) throw new ApiException(400, "Record a review note between 10 and 1,000 characters.");
        List<String> ids = request.paymentIds() == null ? List.of() : request.paymentIds();
        switch (request.action()) {
            case "ACCEPT_VARIANCE" -> {
                if (!Set.of("PARTIAL", "OVERPAID").contains(before.status())) throw new ApiException(409, "Only partial payments and overpayments can have an accepted variance.");
                if (!ids.isEmpty()) throw new ApiException(400, "Do not supply payments when accepting a variance.");
                Invoice invoice = store.invoices().stream().filter(i -> i.id().equals(invoiceId)).findFirst().orElseThrow();
                store.accept(invoiceId, fingerprint(invoice, before.payments(), before.candidates()), note);
            }
            case "REOPEN" -> {
                if (!before.status().equals("RESOLVED")) throw new ApiException(409, "Only an accepted variance can be reopened.");
                if (!ids.isEmpty()) throw new ApiException(400, "Do not supply payments when reopening a variance.");
                store.clearAcceptance(invoiceId);
            }
            case "LINK_PAYMENTS", "UNLINK_PAYMENTS" -> {
                if (ids.isEmpty() || ids.size() > 50 || new HashSet<>(ids).size() != ids.size()) throw new ApiException(400, "Select between 1 and 50 distinct payments.");
                boolean linking = request.action().equals("LINK_PAYMENTS");
                Set<String> allowed = (linking ? before.candidates() : before.payments().stream().filter(PaymentView::manual).toList())
                    .stream().map(PaymentView::id).collect(Collectors.toSet());
                if (!allowed.containsAll(ids)) throw new ApiException(409, "A selected payment is no longer available for this action.");
                store.clearAcceptance(invoiceId);
                for (String id : ids) { if (linking) store.link(invoiceId, id); else store.unlink(invoiceId, id); }
            }
            default -> throw new ApiException(400, "Unsupported review action.");
        }
        CaseView after = buildCases().stream().filter(c -> c.id().equals(invoiceId)).findFirst().orElseThrow();
        store.audit(request.action(), invoiceId, before.invoiceNumber() + ": " + before.status() + " to " + after.status(),
            Map.of("before", before, "after", after, "note", note, "paymentIds", ids));
        return after;
    }
    private String fingerprint(Invoice invoice, List<PaymentView> evidence, List<PaymentView> candidates) {
        return CsvImportService.digest(store.json(List.of(invoice, evidence, candidates)).getBytes(StandardCharsets.UTF_8));
    }
    private static String money(BigDecimal value) { return value.setScale(2).toPlainString(); }
}
