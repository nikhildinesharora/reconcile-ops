package com.reconcileops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.reconcileops.StreamModels.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.reconcileops.StreamModels.Record;

@SpringBootTest(properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:streams;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}", "reconcile.seed-demo=false"
})
@AutoConfigureMockMvc
class StreamIntegrationTest {
    @Autowired StreamService service;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @BeforeEach void clean() {
        jdbc.update("DELETE FROM financial_record"); jdbc.update("DELETE FROM event_inbox"); jdbc.update("DELETE FROM audit_event");
    }
    ObjectNode movement(String key,String kind,long amount,long fee) {
        return StreamScenario.movement(mapper,key,"PAY-1",kind,"BATCH-1",amount,fee,"USD","2026-11-27T12:00:00Z");
    }
    Receipt event(Source source,String id,ObjectNode payload) { return service.enqueue(source,StreamScenario.envelope(mapper,id,payload)); }
    ObjectNode bank(String id,String batch,long amount,String date) {
        return mapper.createObjectNode().put("settlement_id",id).put("batch_id",batch).put("net_minor",amount).put("currency","USD").put("settled_on",date).put("revision",1);
    }
    void pair(String key,String kind,long amount,long fee) {
        event(Source.LEDGER,"l-"+key,movement(key,kind,amount,0)); event(Source.PROCESSOR,"p-"+key,movement(key,kind,amount,fee));
    }
    BatchCase first() { return service.report(LocalDate.of(2026,12,2)).batches().get(0); }
    @Test void enqueueAcknowledgesDurablePendingBeforeProcessing() {
        Receipt r=event(Source.LEDGER,"e1",movement("cap","CHARGE",10000,0));
        assertThat(r.status()).isEqualTo("PENDING"); assertThat(service.report(LocalDate.now()).currentRecords()).isZero();
        assertThat(service.events().get(0).payload()).contains("amount_minor");
        assertThat(service.drain(100).processed()).isEqualTo(1); assertThat(service.events().get(0).attempts()).isEqualTo(1);
    }
    @Test void exactReplayIsIdempotentAndReorderedJsonKeysAreEquivalent() {
        ObjectNode p=movement("cap","CHARGE",10000,0);
        Receipt first=event(Source.LEDGER,"e1",p);
        ObjectNode reordered=mapper.createObjectNode(); List<String> fields=new ArrayList<>(); p.fieldNames().forEachRemaining(fields::add);
        Collections.reverse(fields); fields.forEach(f -> reordered.set(f,p.get(f)));
        assertThat(event(Source.LEDGER,"e1",reordered).id()).isEqualTo(first.id());
        assertThat(service.events()).hasSize(1);
    }
    @Test void reusedEventIdWithDifferentPayloadCannotOverwriteEvidence() {
        event(Source.LEDGER,"e1",movement("cap","CHARGE",10000,0));
        assertThatThrownBy(() -> event(Source.LEDGER,"e1",movement("cap","CHARGE",9999,0)))
            .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status).isEqualTo(409));
        assertThat(service.events().get(0).payload()).contains("10000");
    }
    @Test void newTransportIdForSameBusinessVersionDoesNotDoubleCount() {
        ObjectNode p=movement("cap","CHARGE",10000,0);
        event(Source.LEDGER,"e1",p); event(Source.LEDGER,"e2",p); service.drain(100);
        assertThat(service.report(LocalDate.now()).currentRecords()).isEqualTo(1);
        assertThat(service.queue().get("processed")).isEqualTo(2);
    }
    @Test void conflictingBusinessVersionGoesToDeadLetterWithoutPoisoningBatch() {
        event(Source.LEDGER,"e1",movement("cap","CHARGE",10000,0));
        event(Source.LEDGER,"e2",movement("cap","CHARGE",9900,0));
        DrainResult result=service.drain(100);
        assertThat(result.processed()).isEqualTo(1); assertThat(result.rejected()).isEqualTo(1);
        assertThat(service.events().get(0).errorMessage()).contains("Conflicting");
    }
    @Test void olderPendingSnapshotDeliveredAfterSuccessDoesNotRegressState() {
        event(Source.LEDGER,"l",movement("cap","CHARGE",10000,0));
        event(Source.PROCESSOR,"new",movement("cap","CHARGE",10000,300).put("revision",2));
        event(Source.PROCESSOR,"old",movement("cap","CHARGE",10000,300).put("status","PENDING"));
        event(Source.BANK,"bank",bank("settled","BATCH-1",9700,"2026-12-01")); service.drain(100);
        assertThat(first().status()).isEqualTo("MATCHED"); assertThat(first().expectedNetMinor()).isEqualTo("9700");
    }
    @Test void partialRefundBeforeCaptureEventuallyReconcilesWithExplicitFee() {
        pair("refund","REFUND",2000,0); service.drain(100);
        assertThat(first().breaks()).extracting(Break::code).contains("AWAITING_CAPTURE");
        pair("cap","CHARGE",10000,300); event(Source.BANK,"bank",bank("s","BATCH-1",7700,"2026-12-01")); service.drain(100);
        assertThat(first().status()).isEqualTo("MATCHED"); assertThat(first().refundMinor()).isEqualTo("2000");
    }
    @Test void terminalProcessorStateCannotRegressEvenWithANewerRevision() {
        event(Source.PROCESSOR,"success",movement("cap","CHARGE",10000,300));
        event(Source.PROCESSOR,"invalid-next",movement("cap","CHARGE",10000,300).put("revision",2).put("status","PENDING"));
        assertThat(service.drain(100)).isEqualTo(new DrainResult(1,1,0));
        assertThat(service.events().get(0).errorMessage()).contains("terminal state");
    }
    @Test void revisionCannotRewriteProcessorPrincipal() {
        event(Source.PROCESSOR,"original",movement("cap","CHARGE",10000,300));
        event(Source.PROCESSOR,"changed",movement("cap","CHARGE",9999,300).put("revision",2));
        assertThat(service.drain(100)).isEqualTo(new DrainResult(1,1,0));
        assertThat(service.events("REJECTED")).hasSize(1);
        assertThat(service.events("REJECTED").get(0).errorMessage()).contains("principal");
    }
    @Test void amountDifferenceDoesNotInventFxOrAdditionalFeeCause() {
        pair("cap","CHARGE",10000,300); event(Source.BANK,"bank",bank("s","BATCH-1",9600,"2026-12-01")); service.drain(100);
        assertThat(first().status()).isEqualTo("SETTLEMENT_VARIANCE"); assertThat(first().varianceMinor()).isEqualTo("-100");
        assertThat(first().breaks().get(0).explanation()).contains("No FX spread or unreported fee");
    }
    @Test void ledgerProcessorPrincipalMismatchHasAnExplicitFieldDiff() {
        event(Source.LEDGER,"ledger",movement("cap","CHARGE",9900,0));
        event(Source.PROCESSOR,"processor",movement("cap","CHARGE",10000,300));
        event(Source.BANK,"bank",bank("s","BATCH-1",9700,"2026-12-01")); service.drain(100);
        assertThat(first().status()).isEqualTo("MOVEMENT_MISMATCH");
        assertThat(first().diffs()).containsExactly(new FieldDiff("cap","amount_minor","9900","10000"));
    }
    @Test void apiAcknowledgesQueueAcceptanceAndRejectsUnknownFilter() throws Exception {
        String json=mapper.writeValueAsString(StreamScenario.envelope(mapper,"api-event",movement("cap","CHARGE",10000,0)));
        mvc.perform(post("/api/streams/events/ledger").contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(get("/api/streams/events").param("status","REJECTED")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/streams/events").param("status","UNKNOWN")).andExpect(status().isBadRequest());
    }
    @Test void oversizedSchemaVersionCannotWrapToOne() {
        ObjectNode envelope=StreamScenario.envelope(mapper,"overflow",movement("cap","CHARGE",10000,0)).put("schema_version",4294967297L);
        assertThatThrownBy(() -> service.enqueue(Source.LEDGER,envelope)).isInstanceOf(ApiException.class);
        assertThat(service.events()).isEmpty();
    }
    @Test void unreferencedBankReceiptIsOnlyACandidateEvenWhenAmountAndDateAgree() {
        pair("cap","CHARGE",10000,300); event(Source.BANK,"bank",bank("s","",9700,"2026-12-01")); service.drain(100);
        assertThat(first().status()).isEqualTo("AWAITING_BANK"); assertThat(first().candidates()).hasSize(1);
        assertThat(service.report(LocalDate.of(2026,12,2)).matchedBatches()).isZero();
    }
    @Test void lateBankReceiptIsNotMatchedByAmountAlone() {
        pair("cap","CHARGE",10000,300); event(Source.BANK,"bank",bank("s","BATCH-1",9700,"2026-12-03")); service.drain(100);
        assertThat(first().status()).isEqualTo("TIMING_MISMATCH");
    }
    @Test void missingBankRecordMovesFromWaitingToMissingAfterWeekdayGrace() {
        pair("cap","CHARGE",10000,300); service.drain(100);
        assertThat(first().status()).isEqualTo("AWAITING_BANK");
        assertThat(service.report(LocalDate.of(2026,12,3)).batches().get(0).status()).isEqualTo("MISSING_SETTLEMENT");
    }
    @Test void fridayTPlusTwoMeansTuesdayNotSunday() {
        assertThat(SettlementEngine.businessDays(LocalDate.of(2026,11,27),2)).isEqualTo(LocalDate.of(2026,12,1));
    }
    @Test void samePaymentIdWithTwoChargeIdsIsABreakNotAnIdempotentReplay() {
        pair("cap1","CHARGE",10000,300); pair("cap2","CHARGE",10000,300);
        event(Source.BANK,"bank",bank("s","BATCH-1",19400,"2026-12-01")); service.drain(100);
        assertThat(first().status()).isEqualTo("DUPLICATE_CHARGE");
    }
    @Test void overRefundsAreRejectedAsABusinessBreak() {
        pair("cap","CHARGE",10000,300); pair("refund","REFUND",10001,0); service.drain(100);
        assertThat(first().breaks()).extracting(Break::code).contains("REFUND_EXCEEDS_CHARGE");
    }
    @Test void mixedCurrenciesNeverProduceCombinedFinancialTotals() {
        pair("cap","CHARGE",10000,300);
        event(Source.BANK,"bank",bank("s","BATCH-1",9700,"2026-12-01").put("currency","EUR")); service.drain(100);
        assertThat(first().status()).isEqualTo("CURRENCY_MISMATCH"); assertThat(first().expectedNetMinor()).isNull();
    }
    @Test void integerMinorUnitsRejectFloatAmountsToDeadLetterAndPreserveRawJson() {
        Receipt receipt=event(Source.PROCESSOR,"bad",movement("cap","CHARGE",10000,300).put("amount_minor",100.01));
        assertThat(service.drain(100).rejected()).isEqualTo(1);
        InboxEvent bad=service.events().get(0); assertThat(bad.payload()).contains("100.01");
        assertThat(bad.errorMessage()).contains("integer");
        assertThat(service.retry(receipt.id(),"Retry after checking the import adapter.").status()).isEqualTo("PENDING");
        assertThat(service.drain(100).rejected()).isEqualTo(1); assertThat(service.events().get(0).attempts()).isEqualTo(2);
    }
    @Test void unsupportedCurrencyAndBadDateDoNotCrashOtherEvents() {
        event(Source.BANK,"bad-date",bank("s1","BATCH-1",9700,"2026-02-30"));
        event(Source.BANK,"bad-currency",bank("s2","BATCH-1",9700,"2026-12-01").put("currency","JPY"));
        event(Source.BANK,"ok",bank("s3","BATCH-1",9700,"2026-12-01"));
        assertThat(service.drain(100)).isEqualTo(new DrainResult(1,2,0));
    }
    @Test void conflictingBankCsvRollsBackAllNewInboxRows() {
        event(Source.BANK,"same",bank("s1","BATCH-1",100,"2026-12-01"));
        String csv="event_id,settlement_id,batch_id,currency,net_minor,settled_on,revision,memo\nnew,s2,BATCH-1,USD,100,2026-12-01,1,x\nsame,s1,BATCH-1,USD,999,2026-12-01,1,x\n";
        assertThatThrownBy(() -> service.importBank(csv.getBytes(StandardCharsets.UTF_8))).isInstanceOf(ApiException.class);
        assertThat(service.events()).hasSize(1);
    }
    @Test void scenarioContainsBatchAggregationRefundFeeVarianceAndDeadLetter() {
        service.demo(); DrainResult drained=service.drain(1000);
        assertThat(drained.rejected()).isEqualTo(1);
        Report report=service.report(LocalDate.of(2026,12,2));
        assertThat(report.matchedBatches()).isEqualTo(2);
        assertThat(report.batches()).filteredOn(c -> c.batchId().equals("BATCH-BULK")).singleElement().satisfies(c -> {
            assertThat(c.expectedNetMinor()).isEqualTo("24250"); assertThat(c.evidence()).hasSize(6);
        });
        int count=service.events().size(); service.demo(); assertThat(service.events()).hasSize(count); assertThat(service.drain(100).processed()).isZero();
    }
    @ParameterizedTest
    @ValueSource(longs={42,73})
    void seededChaosCorpusSurvivesDurableProcessingAndTransportReplay(long seed) {
        var corpus=ChaosDataset.generate(mapper,seed,52);
        for (var input:corpus.deliveries()) service.enqueue(input.source(),input.envelope());
        int uniqueDeliveries=corpus.deliveries().size()-corpus.duplicateDeliveries();
        assertThat(service.queue().get("pending")).isEqualTo(uniqueDeliveries);
        assertThat(service.report(ChaosDataset.AS_OF).currentRecords()).isZero();
        for (int batch=0;batch<20 && service.queue().get("pending")>0;batch++) service.drain(37);
        assertThat(service.queue().get("pending")).isZero();
        assertThat(service.queue().get("rejected")).isEqualTo(corpus.expectedRejectedEvents());
        var result=service.report(ChaosDataset.AS_OF);
        var score=ChaosDataset.evaluate(corpus,result,service.queue().get("rejected"));
        assertThat(score.passed()).as(score.toString()).isTrue();
        assertThat(score.falseAutomaticMatches()).isZero();
        int auditBefore=jdbc.queryForObject("SELECT COUNT(*) FROM audit_event",Integer.class);
        var countsBefore=service.queue();
        for (var input:corpus.deliveries()) assertThat(service.enqueue(input.source(),input.envelope()).replayed()).isTrue();
        assertThat(service.queue()).isEqualTo(countsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_event",Integer.class)).isEqualTo(auditBefore);
        assertThat(service.drain(1000).processed()).isZero();
        assertThat(service.report(ChaosDataset.AS_OF)).isEqualTo(result);
    }
    @Test void pureEngineIsDeterministicUnderShuffledDeliveryOrder() {
        List<Record> records=new ArrayList<>();
        for (StreamScenario.Input e:StreamScenario.events(mapper)) if (!e.envelope().path("event_id").asText().equals("processor-invalid-amount")) records.add(StreamNormalizer.parse(e.envelope().path("event_id").asText(),e.source(),e.envelope().get("payload")));
        Report expected=SettlementEngine.reconcile(records,LocalDate.of(2026,12,2));
        Collections.shuffle(records,new Random(27));
        assertThat(SettlementEngine.reconcile(records,LocalDate.of(2026,12,2))).isEqualTo(expected);
    }
}
