package com.reconcileops;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static com.reconcileops.StreamModels.*;
import com.reconcileops.StreamModels.Record;

/** A repeatable engine smoke benchmark, deliberately not an end-to-end load test. */
@EnabledIfSystemProperty(named="reconcile.benchmark",matches="true")
class SettlementBenchmarkTest {
    @Test void measureIndexedEngineOnSyntheticBatchedPayments() throws Exception {
        int transactions=Integer.getInteger("benchmark.transactions",25000);
        if (transactions < 100 || transactions > 1_000_000) throw new IllegalArgumentException("Use 100 through 1,000,000 synthetic payments.");
        SettlementEngine.reconcile(generate(5000),LocalDate.of(2026,12,2));
        List<Record> input=generate(transactions);
        List<Double> elapsed=new ArrayList<>();
        long matched=0;
        for (int i=0;i<3;i++) {
            long start=System.nanoTime(); Report result=SettlementEngine.reconcile(input,LocalDate.of(2026,12,2));
            elapsed.add((System.nanoTime()-start)/1_000_000.0);
            assertThat(result.openBatches()).isZero();
            assertThat(result.batches()).allSatisfy(c -> assertThat(c.varianceMinor()).isEqualTo("0"));
            matched=result.matchedBatches(); assertThat(matched).isEqualTo((transactions+99)/100);
        }
        List<Double> sorted=elapsed.stream().sorted().toList();
        Map<String,Object> report=new LinkedHashMap<>();
        report.put("scope","in-memory normalized settlement engine only; not ingestion, Kafka, database, HTTP, audit, or end-to-end latency");
        report.put("synthetic",true); report.put("payment_count",transactions); report.put("input_records",input.size());
        report.put("matched_batches",matched); report.put("refund_fraction","one partial refund per ten charges");
        report.put("run_ms",elapsed); report.put("median_ms",sorted.get(1));
        report.put("payments_per_second_at_median",transactions/(sorted.get(1)/1000));
        report.put("zero_variance_assertion_passed",true); report.put("warmup_payments",5000);
        report.put("java",System.getProperty("java.version")); report.put("os",System.getProperty("os.name")+" "+System.getProperty("os.arch"));
        report.put("available_processors",Runtime.getRuntime().availableProcessors()); report.put("max_heap_bytes",Runtime.getRuntime().maxMemory());
        report.put("measured_at",Instant.now().toString()); report.put("p99_latency_claimed",false);
        Path output=Path.of("target","benchmark","engine-only.json"); Files.createDirectories(output.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(output.toFile(),report);
        System.out.println(new ObjectMapper().writeValueAsString(report));
    }
    private static List<Record> generate(int count) {
        List<Record> records=new ArrayList<>();
        Instant occurred=Instant.parse("2026-11-27T12:00:00Z"),settled=Instant.parse("2026-12-01T00:00:00Z");
        long net=0;
        for (int i=0;i<count;i++) {
            String payment="p-"+i,batch="b-"+(i/100),key="cap-"+i;
            records.add(new Record("l-"+key,Source.LEDGER,key,payment,Kind.CHARGE,batch,"USD",10000,0,occurred,1,"POSTED",""));
            records.add(new Record("p-"+key,Source.PROCESSOR,key,payment,Kind.CHARGE,batch,"USD",10000,300,occurred,1,"SUCCEEDED","")); net+=9700;
            if (i%10==0) {
                String refund="ref-"+i;
                records.add(new Record("l-"+refund,Source.LEDGER,refund,payment,Kind.REFUND,batch,"USD",1000,0,occurred,1,"POSTED",""));
                records.add(new Record("p-"+refund,Source.PROCESSOR,refund,payment,Kind.REFUND,batch,"USD",1000,0,occurred,1,"SUCCEEDED","")); net-=1000;
            }
            if (i%100==99 || i==count-1) {
                records.add(new Record("bank-"+batch,Source.BANK,"bank-"+batch,"",Kind.SETTLEMENT,batch,"USD",net,0,settled,1,"POSTED","Synthetic benchmark")); net=0;
            }
        }
        Collections.shuffle(records,new Random(42)); return records;
    }
}
