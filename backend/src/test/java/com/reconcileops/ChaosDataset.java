package com.reconcileops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.util.*;
import static com.reconcileops.StreamModels.*;
import static com.reconcileops.StreamScenario.*;

/** Ground truth is declared by fault recipe, never derived from the engine's output. */
final class ChaosDataset {
    private ChaosDataset() {}
    static final String VERSION = "chaos-v1";
    static final LocalDate AS_OF = LocalDate.of(2026,12,2);
    enum Profile {
        EXACT("MATCHED"), PARTIAL_REFUND("MATCHED"), DUPLICATE_DELIVERY("MATCHED"),
        OUT_OF_ORDER("MATCHED"), MISSING_PROCESSOR("AWAITING_PROCESSOR"),
        MISSING_LEDGER("MISSING_LEDGER"), NET_VARIANCE("SETTLEMENT_VARIANCE"),
        DUPLICATE_CHARGE("DUPLICATE_CHARGE"), CURRENCY_MISMATCH("CURRENCY_MISMATCH"),
        EARLY_SETTLEMENT("TIMING_MISMATCH"), WAITING_BANK("AWAITING_BANK"),
        INVALID_AMOUNT("AWAITING_PROCESSOR"), PRINCIPAL_MISMATCH("MOVEMENT_MISMATCH");
        final String expectedStatus;
        Profile(String expectedStatus) { this.expectedStatus=expectedStatus; }
    }
    record Expected(String batchId, Profile profile, String status) {}
    record Corpus(long seed, int paymentCount, List<Input> deliveries, List<Expected> expected,
                  int expectedRejectedEvents, int duplicateDeliveries) {}

    static Corpus generate(ObjectMapper mapper, long seed, int count) {
        if (count < Profile.values().length || count > 200) throw new IllegalArgumentException("Use 13 through 200 cases in the correctness corpus, not the scale benchmark.");
        Random random=new Random(seed);
        String prefix=VERSION+"-s"+Long.toUnsignedString(seed)+"-n"+count;
        List<Input> events=new ArrayList<>(), late=new ArrayList<>();
        List<Expected> expected=new ArrayList<>();
        int rejected=0, duplicates=0;
        for (int i=0;i<count;i++) {
            Profile profile=Profile.values()[i%Profile.values().length];
            String id=prefix+"-"+i, batch=id+"-batch", payment=id+"-pay", capture=id+"-cap";
            String currency=List.of("USD","EUR","GBP").get(random.nextInt(3));
            long gross=10000+random.nextInt(990001), fee=30+random.nextInt(271), net=gross-fee;
            ObjectNode ledger=movement(mapper,capture,payment,"CHARGE",batch,gross,0,currency,"2026-11-27T12:00:00Z");
            ObjectNode processor=movement(mapper,capture,payment,"CHARGE",batch,gross,fee,currency,"2026-11-27T12:00:00Z");
            ObjectNode bank=mapper.createObjectNode().put("settlement_id",id+"-settle").put("batch_id",batch)
                .put("currency",currency).put("net_minor",net).put("settled_on","2026-12-01").put("revision",1)
                .put("memo","Synthetic "+profile.name()+" fixture; no real payment activity.");
            switch (profile) {
                case PARTIAL_REFUND -> {
                    long refund=gross/5;
                    events.add(input(mapper,Source.LEDGER,id+"-lr",movement(mapper,id+"-refund",payment,"REFUND",batch,refund,0,currency,"2026-11-27T13:00:00Z")));
                    events.add(input(mapper,Source.PROCESSOR,id+"-pr",movement(mapper,id+"-refund",payment,"REFUND",batch,refund,0,currency,"2026-11-27T13:00:00Z")));
                    bank.put("net_minor",net-refund);
                }
                case DUPLICATE_DELIVERY -> {
                    events.add(input(mapper,Source.PROCESSOR,id+"-p",processor.deepCopy())); duplicates++;
                }
                case OUT_OF_ORDER -> {
                    processor.put("revision",2);
                    late.add(input(mapper,Source.PROCESSOR,id+"-p-old",processor.deepCopy().put("revision",1).put("status","PENDING")));
                }
                case NET_VARIANCE -> bank.put("net_minor",net-1-random.nextInt(199));
                case DUPLICATE_CHARGE -> {
                    events.add(input(mapper,Source.LEDGER,id+"-l2",movement(mapper,id+"-cap2",payment,"CHARGE",batch,gross,0,currency,"2026-11-27T12:00:00Z")));
                    events.add(input(mapper,Source.PROCESSOR,id+"-p2",movement(mapper,id+"-cap2",payment,"CHARGE",batch,gross,fee,currency,"2026-11-27T12:00:00Z")));
                    bank.put("net_minor",2*net);
                }
                case CURRENCY_MISMATCH -> bank.put("currency",currency.equals("USD") ? "EUR" : "USD");
                case EARLY_SETTLEMENT -> bank.put("settled_on","2026-11-30");
                case INVALID_AMOUNT -> { processor.put("amount_minor","100.01"); rejected++; }
                case PRINCIPAL_MISMATCH -> ledger.put("amount_minor",gross-1);
                default -> { }
            }
            if (profile != Profile.MISSING_LEDGER) events.add(input(mapper,Source.LEDGER,id+"-l",ledger));
            if (profile != Profile.MISSING_PROCESSOR) events.add(input(mapper,Source.PROCESSOR,id+"-p",processor));
            if (profile != Profile.WAITING_BANK) events.add(input(mapper,Source.BANK,id+"-b",bank));
            expected.add(new Expected(batch,profile,profile.expectedStatus));
        }
        Collections.shuffle(events,random);
        Collections.shuffle(late,random);
        events.addAll(late);
        return new Corpus(seed,count,List.copyOf(events),List.copyOf(expected),rejected,duplicates);
    }
    private static Input input(ObjectMapper mapper,Source source,String eventId,ObjectNode payload) {
        return new Input(source,envelope(mapper,eventId,payload));
    }
    record Failure(String batchId,String expected,String actual) {}
    record Score(int expectedBatches,int observedBatches,int correctStatuses,int missingBatches,int unexpectedBatches,
                 int falseAutomaticMatches,int missedValidMatches,int correctlyMatched,int correctlyOpen,
                 int expectedRejectedEvents,int actualRejectedEvents,List<Failure> failures) {
        boolean passed() {
            return correctStatuses==expectedBatches && observedBatches==expectedBatches && missingBatches==0 && unexpectedBatches==0
                && falseAutomaticMatches==0 && missedValidMatches==0 && actualRejectedEvents==expectedRejectedEvents;
        }
    }
    static Score evaluate(Corpus corpus,Report report,int actualRejected) {
        Map<String,BatchCase> actual=new HashMap<>(); report.batches().forEach(b -> actual.put(b.batchId(),b));
        List<Failure> failures=new ArrayList<>();
        int correct=0, missing=0, falseMatches=0, missedMatches=0, trueMatches=0, trueOpen=0;
        for (Expected truth:corpus.expected()) {
            BatchCase observed=actual.remove(truth.batchId());
            if (observed==null) { missing++; failures.add(new Failure(truth.batchId(),truth.status(),"MISSING_CASE")); continue; }
            if (observed.status().equals(truth.status())) correct++;
            else failures.add(new Failure(truth.batchId(),truth.status(),observed.status()));
            boolean shouldMatch=truth.status().equals("MATCHED"), didMatch=observed.status().equals("MATCHED");
            if (!shouldMatch && didMatch) falseMatches++;
            else if (shouldMatch && !didMatch) missedMatches++;
            else if (shouldMatch) trueMatches++;
            else trueOpen++;
        }
        return new Score(corpus.expected().size(),report.batches().size(),correct,missing,actual.size(),falseMatches,
            missedMatches,trueMatches,trueOpen,corpus.expectedRejectedEvents(),actualRejected,List.copyOf(failures));
    }
}
