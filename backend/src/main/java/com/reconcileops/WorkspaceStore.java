package com.reconcileops;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.util.*;
import static com.reconcileops.Models.*;

@Repository
public class WorkspaceStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public WorkspaceStore(JdbcTemplate jdbc, ObjectMapper mapper) { this.jdbc = jdbc; this.mapper = mapper; }
    public void lock() { jdbc.queryForObject("SELECT id FROM workspace_lock WHERE id = 1 FOR UPDATE", Integer.class); }
    public List<Invoice> invoices() {
        return jdbc.query("SELECT * FROM invoice ORDER BY due_date, invoice_number", (r, n) -> new Invoice(
            r.getString("id"), r.getString("invoice_number"), r.getString("customer_id"), r.getString("customer_name"),
            r.getBigDecimal("amount"), r.getString("currency"), r.getDate("due_date").toLocalDate(), r.getString("import_id"), r.getInt("source_row")));
    }
    public List<Payment> payments() {
        return jdbc.query("SELECT * FROM payment ORDER BY paid_date, payment_number", (r, n) -> new Payment(
            r.getString("id"), r.getString("payment_number"), r.getString("customer_id"), r.getString("invoice_number"),
            r.getBigDecimal("amount"), r.getString("currency"), r.getDate("paid_date").toLocalDate(), r.getString("import_id"), r.getInt("source_row")));
    }
    public Map<String, String> links() {
        Map<String, String> result = new TreeMap<>();
        jdbc.query("SELECT payment_id, invoice_id FROM manual_link", r -> { result.put(r.getString(1), r.getString(2)); });
        return result;
    }
    public Map<String, Accepted> accepted() {
        Map<String, Accepted> result = new HashMap<>();
        jdbc.query("SELECT invoice_id, fingerprint, note, created_at FROM accepted_variance", r -> {
            result.put(r.getString(1), new Accepted(r.getString(2), r.getString(3), r.getString(4)));
        });
        return result;
    }
    public void addInvoice(Invoice i) {
        jdbc.update("INSERT INTO invoice VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", i.id(), i.invoiceNumber(), i.customerId(),
            i.customerName(), i.amount(), i.currency(), i.dueDate(), i.importId(), i.sourceRow());
    }
    public void addPayment(Payment p) {
        jdbc.update("INSERT INTO payment VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", p.id(), p.paymentNumber(), p.customerId(),
            p.invoiceNumber(), p.amount(), p.currency(), p.paidDate(), p.importId(), p.sourceRow());
    }
    public void link(String invoiceId, String paymentId) {
        jdbc.update("INSERT INTO manual_link VALUES (?, ?, ?)", paymentId, invoiceId, Instant.now().toString());
    }
    public void unlink(String invoiceId, String paymentId) {
        jdbc.update("DELETE FROM manual_link WHERE invoice_id = ? AND payment_id = ?", invoiceId, paymentId);
    }
    public void clearAcceptance(String invoiceId) { jdbc.update("DELETE FROM accepted_variance WHERE invoice_id = ?", invoiceId); }
    public void accept(String invoiceId, String fingerprint, String note) {
        clearAcceptance(invoiceId);
        jdbc.update("INSERT INTO accepted_variance VALUES (?, ?, ?, ?)", invoiceId, fingerprint, note, Instant.now().toString());
    }
    public List<ImportResult> imports() {
        return jdbc.query("SELECT * FROM import_batch ORDER BY created_at DESC", (r, n) -> new ImportResult(
            r.getString("id"), r.getString("kind"), r.getString("filename"), r.getInt("inserted_count"), r.getInt("skipped_count"), false, r.getString("created_at")));
    }
    public Optional<ImportResult> priorImport(String kind, String checksum) {
        return jdbc.query("SELECT * FROM import_batch WHERE kind = ? AND checksum = ?", (r,n) -> new ImportResult(
            r.getString("id"), kind, r.getString("filename"), 0, r.getInt("inserted_count") + r.getInt("skipped_count"), true, r.getString("created_at")), kind, checksum).stream().findFirst();
    }
    public void addImport(ImportResult batch, String checksum) {
        jdbc.update("INSERT INTO import_batch VALUES (?, ?, ?, ?, ?, ?, ?)", batch.id(), batch.kind(), batch.filename(),
            checksum, batch.insertedCount(), batch.skippedCount(), batch.createdAt());
    }
    public String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Unable to serialize audit evidence", e); }
    }
    public void audit(String type, String entity, String summary, Object evidence) {
        jdbc.update("INSERT INTO audit_event(id, event_type, entity_id, summary, details, created_at) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID().toString(), type, entity, summary, json(evidence), Instant.now().toString());
    }
    public List<AuditView> audit() {
        return jdbc.query("SELECT * FROM audit_event ORDER BY sequence_id DESC", (r,n) -> new AuditView(r.getString("id"),
            r.getString("event_type"), r.getString("entity_id"), r.getString("summary"), r.getString("details"), r.getString("created_at"), "Local reviewer"));
    }
}
