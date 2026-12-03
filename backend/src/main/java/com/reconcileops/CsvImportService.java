package com.reconcileops;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import static com.reconcileops.Models.*;

@Service
public class CsvImportService {
    private final WorkspaceStore store;
    private static final Set<String> CURRENCIES = Set.of("USD", "EUR", "GBP");
    public CsvImportService(WorkspaceStore store) { this.store = store; }
    public static String digest(byte[] content) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    @Transactional
    public ImportResult importCsv(String kind, String filename, byte[] content) {
        if (!Set.of("invoices", "payments").contains(kind)) throw new ApiException(400, "Choose invoices or payments.");
        if (content.length == 0 || content.length > 2 * 1024 * 1024) throw new ApiException(400, "CSV must be nonempty and at most 2 MB.");
        store.lock();
        String checksum = digest(content);
        var previous = store.priorImport(kind, checksum);
        if (previous.isPresent()) return previous.get();
        String text;
        try { text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString(); }
        catch (Exception e) { throw new ApiException(422, "CSV must use UTF-8 encoding."); }
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        String batchId = UUID.randomUUID().toString();
        List<Invoice> invoices = new ArrayList<>();
        List<Payment> payments = new ArrayList<>();
        List<ImportIssue> issues = new ArrayList<>();
        Set<String> identities = new HashSet<>();
        List<String> headers = kind.equals("invoices")
            ? List.of("invoice_number", "customer_id", "customer_name", "amount", "currency", "due_date")
            : List.of("payment_id", "customer_id", "invoice_number", "amount", "currency", "paid_date");
        try (CSVParser parser = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).setTrim(true)
                .setIgnoreEmptyLines(true).setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW).get().parse(new StringReader(text))) {
            if (parser.getHeaderNames().size() != headers.size() || !new HashSet<>(parser.getHeaderNames()).equals(new HashSet<>(headers))) {
                throw new ApiException(422, "CSV headers must be: " + String.join(", ", headers));
            }
            for (CSVRecord row : parser) {
                int line = Math.toIntExact(row.getRecordNumber() + 1);
                if (line > 5001) throw new ApiException(422, "Import at most 5,000 records per file.");
                try {
                    if (!row.isConsistent()) throw new IllegalArgumentException("Column count does not match the header.");
                    String identity = required(row, kind.equals("invoices") ? "invoice_number" : "payment_id", 100);
                    if (!identities.add(identity)) throw new IllegalArgumentException("Duplicate identifier within this file: " + identity);
                    String customer = required(row, "customer_id", 100);
                    String currency = row.get("currency");
                    if (!CURRENCIES.contains(currency)) throw new IllegalArgumentException("Currency must be USD, EUR, or GBP.");
                    String raw = row.get("amount");
                    if (!raw.matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) throw new IllegalArgumentException("Amount must be a positive decimal with at most two decimal places; refunds are not supported.");
                    BigDecimal amount = new BigDecimal(raw).setScale(2);
                    if (amount.signum() <= 0) throw new IllegalArgumentException("Amount must be greater than zero.");
                    if (kind.equals("invoices")) invoices.add(new Invoice(UUID.randomUUID().toString(), identity, customer,
                        required(row, "customer_name", 160), amount, currency, LocalDate.parse(row.get("due_date")), batchId, line));
                    else payments.add(new Payment(UUID.randomUUID().toString(), identity, customer, optional(row, "invoice_number", 100),
                        amount, currency, LocalDate.parse(row.get("paid_date")), batchId, line));
                } catch (RuntimeException e) { issues.add(new ImportIssue(line, "record", e.getMessage())); }
                if (issues.size() >= 100) break;
            }
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw new ApiException(422, "CSV could not be parsed. Check quoting, headers, and column counts."); }
        if (!issues.isEmpty()) throw new ApiException(422, "Import rejected; no rows were saved.", issues);
        if (invoices.isEmpty() && payments.isEmpty()) throw new ApiException(422, "CSV contains no data records.");
        Map<String, Invoice> existingInvoices = new HashMap<>();
        store.invoices().forEach(i -> existingInvoices.put(i.invoiceNumber(), i));
        Map<String, Payment> existingPayments = new HashMap<>();
        store.payments().forEach(p -> existingPayments.put(p.paymentNumber(), p));
        List<Invoice> newInvoices = new ArrayList<>();
        List<Payment> newPayments = new ArrayList<>();
        for (Invoice i : invoices) {
            Invoice old = existingInvoices.get(i.invoiceNumber());
            if (old == null) newInvoices.add(i);
            else if (!List.of(old.customerId(), old.customerName(), old.amount(), old.currency(), old.dueDate())
                    .equals(List.of(i.customerId(), i.customerName(), i.amount(), i.currency(), i.dueDate()))) {
                issues.add(new ImportIssue(i.sourceRow(), "invoice_number", "Existing invoice has different values: " + i.invoiceNumber()));
            }
        }
        for (Payment p : payments) {
            Payment old = existingPayments.get(p.paymentNumber());
            if (old == null) newPayments.add(p);
            else if (!List.of(old.customerId(), old.invoiceNumber(), old.amount(), old.currency(), old.paidDate())
                    .equals(List.of(p.customerId(), p.invoiceNumber(), p.amount(), p.currency(), p.paidDate()))) {
                issues.add(new ImportIssue(p.sourceRow(), "payment_id", "Existing payment has different values: " + p.paymentNumber()));
            }
        }
        if (!issues.isEmpty()) throw new ApiException(409, "Conflicting identifiers; no rows were saved.", issues);
        String safeName = filename == null ? "upload.csv" : filename.replaceAll(".*[\\\\/]", "");
        safeName = safeName.substring(0, Math.min(safeName.length(), 180));
        int inserted = newInvoices.size() + newPayments.size();
        ImportResult result = new ImportResult(batchId, kind, safeName, inserted, invoices.size() + payments.size() - inserted, false, Instant.now().toString());
        store.addImport(result, checksum);
        newInvoices.forEach(store::addInvoice);
        newPayments.forEach(store::addPayment);
        store.audit("IMPORT_COMPLETED", batchId, "Imported " + inserted + " " + kind + " from " + safeName, result);
        return result;
    }
    private static String required(CSVRecord row, String field, int max) {
        String value = optional(row, field, max);
        if (value.isBlank()) throw new IllegalArgumentException(field + " is required.");
        return value;
    }
    private static String optional(CSVRecord row, String field, int max) {
        String value = row.get(field);
        if (value.length() > max || value.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException(field + " contains invalid text or exceeds " + max + " characters.");
        return value;
    }
}
