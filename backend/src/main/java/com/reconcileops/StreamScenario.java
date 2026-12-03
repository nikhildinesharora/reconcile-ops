package com.reconcileops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import static com.reconcileops.StreamModels.*;

/** Explicitly fictional normalized callbacks, not real Stripe or Adyen payloads. */
public final class StreamScenario {
    private StreamScenario() {}
    public record Input(Source source, ObjectNode envelope) {}
    public static List<Input> events(ObjectMapper mapper) {
        List<Input> events = new ArrayList<>();
        pair(events, mapper, "cap-refund", "pay-001", "CHARGE", "BATCH-REFUND", 10000,300,"USD","2026-11-27T12:00:00Z");
        pair(events, mapper, "refund-001", "pay-001", "REFUND", "BATCH-REFUND", 2000,0,"USD","2026-11-27T13:00:00Z");
        // Latest success is delivered before an older pending snapshot.
        events.add(new Input(Source.PROCESSOR, envelope(mapper,"processor-cap-refund-v2",movement(mapper,"cap-refund","pay-001","CHARGE","BATCH-REFUND",10000,300,"USD","2026-11-27T12:00:00Z").put("revision",2))));
        events.add(new Input(Source.PROCESSOR, envelope(mapper,"processor-cap-refund-v0",movement(mapper,"cap-refund","pay-001","CHARGE","BATCH-REFUND",10000,300,"USD","2026-11-27T11:00:00Z").put("status","PENDING"))));
        // The original succeeded v1 is removed; v2 and late v1 are the authoritative scenario.
        events.removeIf(e -> e.envelope().path("event_id").asText().equals("processor-cap-refund"));
        pair(events, mapper, "cap-bulk-1", "pay-002", "CHARGE", "BATCH-BULK",20000,600,"USD","2026-11-27T12:00:00Z");
        pair(events, mapper, "cap-bulk-2", "pay-003", "CHARGE", "BATCH-BULK",5000,150,"USD","2026-11-27T12:00:00Z");
        pair(events, mapper, "cap-fee", "pay-004", "CHARGE", "BATCH-FEE",10000,300,"USD","2026-11-27T12:00:00Z");
        pair(events, mapper, "cap-wait", "pay-005", "CHARGE", "BATCH-WAIT",5000,150,"USD","2026-12-02T12:00:00Z");
        pair(events, mapper, "cap-no-ref", "pay-006", "CHARGE", "BATCH-NO-REFERENCE",8000,240,"USD","2026-11-27T12:00:00Z");
        pair(events, mapper, "cap-currency", "pay-007", "CHARGE", "BATCH-CURRENCY",10000,300,"USD","2026-11-27T12:00:00Z");
        events.stream().filter(e -> e.envelope().path("event_id").asText().equals("processor-cap-currency")).findFirst().ifPresent(e -> ((ObjectNode)e.envelope().get("payload")).put("currency","EUR"));
        pair(events, mapper, "cap-duplicate-1", "pay-008", "CHARGE", "BATCH-DUPLICATE",10000,300,"USD","2026-11-27T12:00:00Z");
        pair(events, mapper, "cap-duplicate-2", "pay-008", "CHARGE", "BATCH-DUPLICATE",10000,300,"USD","2026-11-27T12:00:00Z");
        pair(events, mapper, "cap-movement", "pay-010", "CHARGE", "BATCH-MOVEMENT",5000,150,"USD","2026-11-27T12:00:00Z");
        events.stream().filter(e -> e.envelope().path("event_id").asText().equals("ledger-cap-movement")).findFirst().ifPresent(e -> ((ObjectNode)e.envelope().get("payload")).put("amount_minor",4900));
        ObjectNode bad = movement(mapper,"bad-amount","pay-009","CHARGE","BATCH-BAD",10000,0,"USD","2026-11-27T12:00:00Z").put("amount_minor","12.34");
        events.add(new Input(Source.PROCESSOR,envelope(mapper,"processor-invalid-amount",bad)));
        // Deterministic disorder, including refunds before their captures.
        Collections.reverse(events);
        return events;
    }
    static ObjectNode envelope(ObjectMapper mapper,String id,ObjectNode payload) {
        ObjectNode e = mapper.createObjectNode().put("schema_version",1).put("event_id",id);
        e.set("payload",payload); return e;
    }
    static ObjectNode movement(ObjectMapper mapper,String id,String payment,String kind,String batch,long amount,long fee,String currency,String time) {
        return mapper.createObjectNode().put("movement_id",id).put("payment_id",payment).put("kind",kind).put("batch_id",batch)
            .put("currency",currency).put("amount_minor",amount).put("fee_minor",fee).put("occurred_at",time).put("revision",1).put("status","SUCCEEDED");
    }
    private static void pair(List<Input> target,ObjectMapper mapper,String id,String payment,String kind,String batch,long amount,long fee,String currency,String time) {
        target.add(new Input(Source.LEDGER,envelope(mapper,"ledger-"+id,movement(mapper,id,payment,kind,batch,amount,0,currency,time))));
        target.add(new Input(Source.PROCESSOR,envelope(mapper,"processor-"+id,movement(mapper,id,payment,kind,batch,amount,fee,currency,time))));
    }
}
