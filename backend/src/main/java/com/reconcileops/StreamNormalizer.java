package com.reconcileops;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import static com.reconcileops.StreamModels.*;
import com.reconcileops.StreamModels.Record;

final class StreamNormalizer {
    private StreamNormalizer() {}
    static Record parse(String id, Source source, JsonNode p) {
        if (!p.isObject()) throw new ApiException(400, "Payload must be a JSON object.");
        String currency = text(p, "currency", false);
        if (!Set.of("USD", "EUR", "GBP").contains(currency)) throw new ApiException(400, "Unsupported currency; use USD, EUR, or GBP.");
        long revision = integer(p, "revision", 1, 1_000_000_000L);
        if (source == Source.BANK) {
            try {
                return new Record(id, source, text(p,"settlement_id",false), "", Kind.SETTLEMENT,
                    text(p,"batch_id",true), currency, integer(p,"net_minor",-1_000_000_000_000L,1_000_000_000_000L), 0,
                    LocalDate.parse(text(p,"settled_on",false)).atStartOfDay(ZoneOffset.UTC).toInstant(), revision,
                    "POSTED", memo(p));
            } catch (DateTimeException e) { throw new ApiException(400, "settled_on must be a valid ISO date."); }
        }
        Kind kind;
        try { kind = Kind.valueOf(text(p,"kind",false)); }
        catch (IllegalArgumentException e) { throw new ApiException(400, "kind must be CHARGE or REFUND."); }
        if (kind == Kind.SETTLEMENT) throw new ApiException(400, "Only bank records can be settlements.");
        String status = source == Source.LEDGER ? "POSTED" : text(p,"status",false);
        if (source == Source.PROCESSOR && !Set.of("PENDING","SUCCEEDED","FAILED").contains(status)) throw new ApiException(400,"Unknown processor status.");
        long amount = integer(p,"amount_minor",1,1_000_000_000_000L);
        long fee = source == Source.PROCESSOR ? integer(p,"fee_minor",0,amount) : 0;
        try {
            return new Record(id, source, text(p,"movement_id",false), text(p,"payment_id",false), kind,
                text(p,"batch_id",false), currency, amount, fee, Instant.parse(text(p,"occurred_at",false)), revision, status, memo(p));
        } catch (DateTimeException e) { throw new ApiException(400,"occurred_at must be an ISO timestamp with a timezone."); }
    }
    static String text(JsonNode p, String field, boolean blank) {
        JsonNode v = p.get(field);
        if (v == null || !v.isTextual()) throw new ApiException(400, field + " must be text.");
        String value = v.textValue();
        if ((!blank && value.isBlank()) || value.length() > 100 || !value.equals(value.strip()) || value.chars().anyMatch(Character::isISOControl))
            throw new ApiException(400, field + " must be at most 100 characters, without surrounding whitespace or control characters.");
        return value;
    }
    private static String memo(JsonNode p) {
        JsonNode v = p.get("memo");
        if (v == null) return "";
        if (!v.isTextual() || v.textValue().length() > 500) throw new ApiException(400,"memo must be text, at most 500 characters.");
        return v.textValue();
    }
    private static long integer(JsonNode p, String field, long min, long max) {
        JsonNode v = p.get(field);
        if (v == null || !v.isIntegralNumber() || !v.canConvertToLong() || v.longValue() < min || v.longValue() > max)
            throw new ApiException(400, field + " must be an integer from " + min + " through " + max + ". No floating-point amounts are accepted.");
        return v.longValue();
    }
}
