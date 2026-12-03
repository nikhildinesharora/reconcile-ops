package com.reconcileops;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class StreamModels {
    private StreamModels() {}
    public enum Source { LEDGER, PROCESSOR, BANK }
    public enum Kind { CHARGE, REFUND, SETTLEMENT }
    public record Record(String eventId, Source source, String key, String paymentId, Kind kind, String batchId,
                         String currency, long amountMinor, long feeMinor, Instant occurredAt, long revision,
                         String status, String memo) {}
    public record Receipt(String id, Source source, String externalId, String status, boolean replayed) {}
    public record InboxEvent(String id, Source source, String externalId, String status, String errorMessage,
                             int attempts, String receivedAt, String processedAt, String payload) {}
    public record DrainResult(int processed, int rejected, int remaining) {}
    public record Break(String code, String field, String expected, String actual, String explanation) {}
    public record FieldDiff(String movementId, String field, String ledger, String processor) {}
    public record BatchCase(String batchId, String currency, String status, String expectedNetMinor,
                            String bankNetMinor, String varianceMinor, String chargeMinor, String refundMinor,
                            String feeMinor, String expectedSettlementDate, List<Break> breaks,
                            List<FieldDiff> diffs, List<Record> evidence, List<Record> candidates) {}
    public record Report(LocalDate asOf, int inputEvents, int currentRecords, long matchedBatches,
                         long openBatches, List<BatchCase> batches) {}
    public record Retry(String note) {}
}
