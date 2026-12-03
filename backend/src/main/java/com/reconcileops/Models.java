package com.reconcileops;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class Models {
    private Models() {}
    public record Invoice(String id, String invoiceNumber, String customerId, String customerName,
                          BigDecimal amount, String currency, LocalDate dueDate, String importId, int sourceRow) {}
    public record Payment(String id, String paymentNumber, String customerId, String invoiceNumber,
                          BigDecimal amount, String currency, LocalDate paidDate, String importId, int sourceRow) {}
    public record PaymentView(String id, String paymentNumber, String customerId, String invoiceNumber,
                              String amount, String currency, String paidDate, String assignedInvoiceId,
                              boolean manual, String importId, int sourceRow) {}
    public record CaseView(String id, String invoiceNumber, String customerId, String customerName,
                           String amount, String currency, String dueDate, String paidAmount, String difference,
                           String status, String reason, String revision, List<PaymentView> payments,
                           List<PaymentView> candidates, String note, String importId, int sourceRow) {}
    public record CurrencyTotal(String currency, String invoiced, String received, String outstanding) {}
    public record Summary(int invoiceCount, int paymentCount, long matchedCount, long exceptionCount,
                          long resolvedCount, long unlinkedPaymentCount, List<CurrencyTotal> totals,
                          String dataMode) {}
    public record ImportIssue(int row, String field, String message) {}
    public record ImportResult(String id, String kind, String filename, int insertedCount, int skippedCount,
                               boolean replayed, String createdAt) {}
    public record AuditView(String id, String eventType, String entityId, String summary, String details,
                            String createdAt, String actor) {}
    public record Resolution(@NotBlank String revision, @NotBlank String action,
                             @NotBlank @Size(min=10, max=1000) String note, List<String> paymentIds) {}
    public record Accepted(String fingerprint, String note, String createdAt) {}
}
