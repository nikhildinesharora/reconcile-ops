package com.reconcileops;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.reconcileops.StreamModels.*;
import com.reconcileops.StreamModels.Record;

class ChaosEvaluationTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private record Run(Report report,int rejected) {}
    private Run process(ChaosDataset.Corpus corpus) {
        List<Record> normalized=new ArrayList<>(); int rejected=0;
        for (StreamScenario.Input event:corpus.deliveries()) {
            try {
                normalized.add(StreamNormalizer.parse(event.envelope().path("event_id").asText(),event.source(),event.envelope().get("payload")));
            } catch (ApiException e) { rejected++; }
        }
        return new Run(SettlementEngine.reconcile(normalized,ChaosDataset.AS_OF),rejected);
    }
    @Test void evaluateKnownFaultsAcrossTwelveSeeds() throws Exception {
        List<ChaosDataset.Score> scores=new ArrayList<>();
        List<Map<String,Object>> runs=new ArrayList<>();
        int count=ChaosDataset.Profile.values().length*8;
        for (long seed:List.of(0L,1L,7L,42L,73L,99L,2026L,12345L,99999L,-1L,Long.MIN_VALUE,Long.MAX_VALUE)) {
            var corpus=ChaosDataset.generate(mapper,seed,count); Run result=process(corpus);
            var score=ChaosDataset.evaluate(corpus,result.report(),result.rejected()); scores.add(score);
            runs.add(Map.of("seed",Long.toString(seed),"deliveries",corpus.deliveries().size(),"duplicate_deliveries",corpus.duplicateDeliveries(),"score",score));
        }
        Map<String,Object> evidence=new LinkedHashMap<>();
        evidence.put("generator_version",ChaosDataset.VERSION);
        evidence.put("scope","Synthetic recipe-labeled normalizer and engine correctness corpus. Not HTTP, SQL durability, latency, or production accuracy.");
        evidence.put("policy_clock",ChaosDataset.AS_OF.toString()); evidence.put("seed_count",runs.size());
        evidence.put("batch_cases",scores.stream().mapToInt(ChaosDataset.Score::expectedBatches).sum());
        evidence.put("correct_statuses",scores.stream().mapToInt(ChaosDataset.Score::correctStatuses).sum());
        evidence.put("false_automatic_matches",scores.stream().mapToInt(ChaosDataset.Score::falseAutomaticMatches).sum());
        evidence.put("missed_valid_matches",scores.stream().mapToInt(ChaosDataset.Score::missedValidMatches).sum());
        evidence.put("correctly_matched",scores.stream().mapToInt(ChaosDataset.Score::correctlyMatched).sum());
        evidence.put("correctly_open",scores.stream().mapToInt(ChaosDataset.Score::correctlyOpen).sum());
        evidence.put("actual_rejected_events",scores.stream().mapToInt(ChaosDataset.Score::actualRejectedEvents).sum());
        evidence.put("profiles",Arrays.stream(ChaosDataset.Profile.values()).map(Enum::name).toList());
        evidence.put("runs",runs);
        Path target=Path.of("target","chaos","correctness.json"); Files.createDirectories(target.getParent());
        mapper.writerWithDefaultPrettyPrinter().writeValue(target.toFile(),evidence);
        assertThat(scores).allSatisfy(score -> assertThat(score.passed()).as(score.toString()).isTrue());
    }
    @Test void sameSeedReproducesPayloadsGroundTruthAndDeliveryOrder() {
        assertThat(ChaosDataset.generate(mapper,42,52)).isEqualTo(ChaosDataset.generate(mapper,42,52));
        assertThat(ChaosDataset.generate(mapper,42,52).deliveries()).isNotEqualTo(ChaosDataset.generate(mapper,73,52).deliveries());
    }
    @Test void allRecipesAppearAndOldSnapshotsAreDeliveredAfterSuccess() {
        var corpus=ChaosDataset.generate(mapper,42,52);
        assertThat(corpus.expected()).extracting(ChaosDataset.Expected::profile).containsAll(List.of(ChaosDataset.Profile.values()));
        for (var truth:corpus.expected()) if (truth.profile()==ChaosDataset.Profile.OUT_OF_ORDER) {
            var versions=corpus.deliveries().stream().filter(e -> e.source()==Source.PROCESSOR && e.envelope().path("payload").path("batch_id").asText().equals(truth.batchId())).toList();
            assertThat(versions).extracting(e -> e.envelope().path("payload").path("revision").asInt()).containsExactly(2,1);
        }
    }
    @Test void evaluatorDetectsADeliberatelyFalseAutomaticMatch() {
        var corpus=ChaosDataset.generate(mapper,42,26); Run run=process(corpus);
        BatchCase original=run.report().batches().stream().filter(b -> !b.status().equals("MATCHED")).findFirst().orElseThrow();
        BatchCase falseMatch=new BatchCase(original.batchId(),original.currency(),"MATCHED",original.expectedNetMinor(),original.bankNetMinor(),original.varianceMinor(),original.chargeMinor(),original.refundMinor(),original.feeMinor(),original.expectedSettlementDate(),List.of(),original.diffs(),original.evidence(),original.candidates());
        List<BatchCase> corrupted=new ArrayList<>(run.report().batches()); corrupted.remove(original); corrupted.add(falseMatch);
        var score=ChaosDataset.evaluate(corpus,new Report(ChaosDataset.AS_OF,0,0,0,0,corrupted),run.rejected());
        assertThat(score.falseAutomaticMatches()).isEqualTo(1); assertThat(score.passed()).isFalse();
    }
    @Test void missingCasesAreNotCountedAsCorrectlyOpen() {
        var corpus=ChaosDataset.generate(mapper,42,26); Run run=process(corpus);
        List<BatchCase> missing=new ArrayList<>(run.report().batches()); missing.remove(0);
        var score=ChaosDataset.evaluate(corpus,new Report(ChaosDataset.AS_OF,0,0,0,0,missing),run.rejected());
        assertThat(score.missingBatches()).isEqualTo(1); assertThat(score.correctlyMatched()+score.correctlyOpen()).isEqualTo(25);
        assertThat(score.passed()).isFalse();
    }
    @Test void negativeMissedMatchAndUnexpectedCaseControlsFailTheEvaluation() {
        var corpus=ChaosDataset.generate(mapper,73,26); Run run=process(corpus);
        List<ChaosDataset.Expected> wrong=new ArrayList<>(corpus.expected());
        var open=wrong.stream().filter(e -> !e.status().equals("MATCHED")).findFirst().orElseThrow();
        wrong.set(wrong.indexOf(open),new ChaosDataset.Expected(open.batchId(),open.profile(),"MATCHED"));
        var changed=new ChaosDataset.Corpus(corpus.seed(),corpus.paymentCount(),corpus.deliveries(),wrong,corpus.expectedRejectedEvents(),corpus.duplicateDeliveries());
        assertThat(ChaosDataset.evaluate(changed,run.report(),run.rejected()).missedValidMatches()).isEqualTo(1);
        List<ChaosDataset.Expected> subset=corpus.expected().subList(1,corpus.expected().size());
        var shortened=new ChaosDataset.Corpus(corpus.seed(),corpus.paymentCount(),corpus.deliveries(),subset,corpus.expectedRejectedEvents(),corpus.duplicateDeliveries());
        assertThat(ChaosDataset.evaluate(shortened,run.report(),run.rejected()).unexpectedBatches()).isEqualTo(1);
    }
    @Test void duplicatedReportedCasesCannotInflateTheScore() {
        var corpus=ChaosDataset.generate(mapper,42,26); Run run=process(corpus);
        List<BatchCase> duplicated=new ArrayList<>(run.report().batches()); duplicated.add(duplicated.get(0));
        var score=ChaosDataset.evaluate(corpus,new Report(ChaosDataset.AS_OF,0,0,0,0,duplicated),run.rejected());
        assertThat(score.observedBatches()).isEqualTo(27); assertThat(score.passed()).isFalse();
    }
    @Test void rejectUnboundedCorrectnessCorpora() {
        assertThatThrownBy(() -> ChaosDataset.generate(mapper,0,0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChaosDataset.generate(mapper,0,1000000)).isInstanceOf(IllegalArgumentException.class);
    }
}
