package com.reconcileops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static com.reconcileops.Models.*;

@SpringBootTest(properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}",
    "reconcile.seed-demo=false"
})
@AutoConfigureMockMvc
class WorkspaceIntegrationTest {
    @Autowired CsvImportService imports;
    @Autowired ReconciliationService service;
    @Autowired WorkspaceStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    static final String IH = "invoice_number,customer_id,customer_name,amount,currency,due_date\n";
    static final String PH = "payment_id,customer_id,invoice_number,amount,currency,paid_date\n";
    @BeforeEach void clean() {
        for (String table : List.of("audit_event", "manual_link", "accepted_variance", "payment", "invoice", "import_batch")) jdbc.update("DELETE FROM " + table);
    }
    ImportResult upload(String kind, String body) { return imports.importCsv(kind, "test.csv", body.getBytes(StandardCharsets.UTF_8)); }
    void invoice(String amount) { upload("invoices", IH + "I-1,C-1,Example," + amount + ",USD,2026-12-01\n"); }
    void payment(String id, String reference, String amount) { upload("payments", PH + id + ",C-1," + reference + "," + amount + ",USD,2026-12-01\n"); }
    CaseView first() { return service.cases().get(0); }
    Resolution action(CaseView row, String action, String... ids) { return new Resolution(row.revision(), action, "Reviewed against the original remittance advice.", List.of(ids)); }

    @Test void matchesOnlyExactReferenceCustomerCurrencyAndTotal() {
        invoice("100.00"); payment("P-1", "I-1", "100.00");
        assertThat(first().status()).isEqualTo("MATCHED");
        assertThat(first().difference()).isEqualTo("0.00");
    }
    @Test void partialIsNotWrittenOffAutomatically() {
        invoice("100.00"); payment("P-1", "I-1", "60.00");
        assertThat(first().status()).isEqualTo("PARTIAL");
        assertThat(first().difference()).isEqualTo("-40.00");
    }
    @Test void overpaymentRemainsAnException() {
        invoice("100.00"); payment("P-1", "I-1", "110.00");
        assertThat(first().status()).isEqualTo("OVERPAID");
    }
    @Test void currencyMismatchNeverConvertsOrCountsThePayment() {
        invoice("100.00"); upload("payments", PH + "P-1,C-1,I-1,100.00,EUR,2026-12-01\n");
        assertThat(first().status()).isEqualTo("CURRENCY_MISMATCH");
        assertThat(first().paidAmount()).isEqualTo("0.00");
        assertThat(service.summary().totals()).extracting(CurrencyTotal::currency).containsExactly("EUR", "USD");
        assertThat(service.summary().unlinkedPaymentCount()).isEqualTo(1);
    }
    @Test void wrongCustomerDoesNotCountEvenWithTheSameReference() {
        invoice("100.00"); upload("payments", PH + "P-1,C-2,I-1,100.00,USD,2026-12-01\n");
        assertThat(first().status()).isEqualTo("CUSTOMER_MISMATCH");
        assertThat(first().paidAmount()).isEqualTo("0.00");
    }
    @Test void noReferenceRequiresHumanLinkEvenForUniqueExactAmount() {
        invoice("100.00"); payment("P-1", "", "100.00");
        CaseView before = first();
        assertThat(before.status()).isEqualTo("AMBIGUOUS");
        CaseView after = service.resolve(before.id(), action(before, "LINK_PAYMENTS", before.candidates().get(0).id()));
        assertThat(after.status()).isEqualTo("MATCHED");
        assertThat(after.payments().get(0).manual()).isTrue();
        assertThat(store.audit().get(0).details()).contains("before", "after", "Reviewed against");
    }
    @Test void partialPaymentsCanSumExactlyWithoutFloatingPointError() {
        invoice("0.30"); payment("P-1", "I-1", "0.10"); payment("P-2", "I-1", "0.20");
        assertThat(first().status()).isEqualTo("MATCHED");
        assertThat(first().paidAmount()).isEqualTo("0.30");
    }
    @Test void identicalFileIsIdempotentWithoutAnotherImportOrAuditEvent() {
        String text = IH + "I-1,C-1,Example,100.00,USD,2026-12-01\n";
        var first = upload("invoices", text);
        var second = upload("invoices", text);
        assertThat(second.replayed()).isTrue();
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.insertedCount()).isZero();
        assertThat(store.imports()).hasSize(1);
        assertThat(store.audit()).hasSize(1);
    }
    @Test void changedFileWithIdenticalRecordsSkipsExistingIdentifiers() {
        invoice("100.00");
        var batch = upload("invoices", IH + "I-1,C-1,Example,100,USD,2026-12-01\nI-2,C-2,Other,20,USD,2026-12-02\n");
        assertThat(batch.insertedCount()).isEqualTo(1);
        assertThat(batch.skippedCount()).isEqualTo(1);
        assertThat(store.invoices()).hasSize(2);
    }
    @Test void conflictsRejectTheWholeFileIncludingPreviouslyValidNewRows() {
        invoice("100.00");
        assertThatThrownBy(() -> upload("invoices", IH + "I-2,C-2,Other,20.00,USD,2026-12-02\nI-1,C-1,Example,101.00,USD,2026-12-01\n")).isInstanceOf(ApiException.class);
        assertThat(store.invoices()).hasSize(1);
        assertThat(store.imports()).hasSize(1);
        assertThat(store.audit()).hasSize(1);
    }
    @Test void invalidRowsRejectAllRecordsAndExposeRecordNumbers() {
        assertThatThrownBy(() -> upload("invoices", IH + "I-1,C-1,Example,100.00,USD,2026-12-01\nI-2,C-2,Other,2.999,USD,2026-12-02\n"))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.issues.get(0).row()).isEqualTo(3));
        assertThat(store.invoices()).isEmpty();
        assertThat(store.imports()).isEmpty();
    }
    @Test void duplicatedIdentifiersInsideOneFileAreRejected() {
        assertThatThrownBy(() -> upload("invoices", IH + "I-1,C-1,Example,100.00,USD,2026-12-01\nI-1,C-1,Example,100.00,USD,2026-12-01\n")).isInstanceOf(ApiException.class);
        assertThat(store.invoices()).isEmpty();
    }
    @Test void quotedCommasAndUtf8BomAreHandledByTheCsvParser() {
        upload("invoices", "\uFEFF" + IH + "I-1,C-1,\"Example, LLC\",100.00,USD,2026-12-01\n");
        assertThat(store.invoices().get(0).customerName()).isEqualTo("Example, LLC");
    }
    @ParameterizedTest
    @ValueSource(strings={"0", "-10.00", "1e2", "1.001", "NaN", "$100", "1,000"})
    void unsupportedAmountsAreRejected(String amount) {
        assertThatThrownBy(() -> upload("invoices", IH + "I-1,C-1,Example,\"" + amount + "\",USD,2026-12-01\n")).isInstanceOf(ApiException.class);
        assertThat(store.invoices()).isEmpty();
    }
    @Test void invalidDateIsNotNormalizedSilently() {
        assertThatThrownBy(() -> upload("invoices", IH + "I-1,C-1,Example,100.00,USD,2026-02-30\n")).isInstanceOf(ApiException.class);
    }
    @Test void extraOrDuplicatedHeadersAreRejected() {
        assertThatThrownBy(() -> upload("invoices", IH.replace("customer_name", "customer_id") + "I-1,C-1,Example,100.00,USD,2026-12-01\n")).isInstanceOf(ApiException.class);
    }
    @Test void unsupportedCurrencyIsRejected() {
        assertThatThrownBy(() -> upload("invoices", IH + "I-1,C-1,Example,100.00,JPY,2026-12-01\n")).isInstanceOf(ApiException.class);
    }
    @Test void emptyAndOversizedFilesAreRejected() {
        assertThatThrownBy(() -> imports.importCsv("invoices", "empty.csv", new byte[0])).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> imports.importCsv("invoices", "large.csv", new byte[2*1024*1024+1])).isInstanceOf(ApiException.class);
    }
    @Test void invalidUtf8IsRejected() {
        assertThatThrownBy(() -> imports.importCsv("invoices", "bad.csv", new byte[]{(byte)0xC3, (byte)0x28})).isInstanceOf(ApiException.class);
    }
    @Test void humanVarianceAcceptancePreservesOriginalAmountsAndCanBeReopened() {
        invoice("100.00"); payment("P-1", "I-1", "90.00");
        CaseView original = first();
        CaseView resolved = service.resolve(original.id(), action(original, "ACCEPT_VARIANCE"));
        assertThat(resolved.status()).isEqualTo("RESOLVED");
        assertThat(resolved.amount()).isEqualTo("100.00");
        assertThat(resolved.paidAmount()).isEqualTo("90.00");
        assertThat(resolved.difference()).isEqualTo("-10.00");
        assertThat(service.resolve(resolved.id(), action(resolved, "REOPEN")).status()).isEqualTo("PARTIAL");
    }
    @Test void reviewChangesInvalidateAnOlderDecisionEvenWhenPaymentEvidenceIsUnchanged() {
        invoice("100.00"); payment("P-1", "I-1", "90.00");
        CaseView original = first();
        CaseView accepted = service.resolve(original.id(), action(original, "ACCEPT_VARIANCE"));
        CaseView reopened = service.resolve(accepted.id(), action(accepted, "REOPEN"));
        CaseView acceptedAgain = service.resolve(reopened.id(), action(reopened, "ACCEPT_VARIANCE"));
        assertThat(acceptedAgain.revision()).isNotEqualTo(accepted.revision());
        assertThatThrownBy(() -> service.resolve(accepted.id(), action(accepted, "REOPEN")))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status).isEqualTo(409));
        assertThat(first().status()).isEqualTo("RESOLVED");
    }
    @Test void newEvidenceReopensAnAcceptedVarianceAndRejectsAStaleReview() {
        invoice("100.00"); payment("P-1", "I-1", "90.00");
        CaseView before = first(); service.resolve(before.id(), action(before, "ACCEPT_VARIANCE"));
        payment("P-2", "I-1", "20.00");
        assertThat(first().status()).isEqualTo("OVERPAID");
        assertThatThrownBy(() -> service.resolve(before.id(), action(before, "ACCEPT_VARIANCE")))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status).isEqualTo(409));
    }
    @Test void onePaymentCannotBeLinkedToTwoInvoices() {
        invoice("100.00"); upload("invoices", IH + "I-2,C-1,Example,100.00,USD,2026-12-02\n"); payment("P-1", "", "100.00");
        var before = service.cases();
        String payment = before.get(0).candidates().get(0).id();
        service.resolve(before.get(0).id(), action(before.get(0), "LINK_PAYMENTS", payment));
        assertThatThrownBy(() -> service.resolve(before.get(1).id(), action(before.get(1), "LINK_PAYMENTS", payment))).isInstanceOf(ApiException.class);
        assertThat(store.links()).hasSize(1);
    }
    @Test void manualLinkCanBeUndoneWithAnAuditTrail() {
        invoice("100.00"); payment("P-1", "", "100.00");
        CaseView before = first(); String payment = before.candidates().get(0).id();
        CaseView linked = service.resolve(before.id(), action(before, "LINK_PAYMENTS", payment));
        assertThat(service.resolve(linked.id(), action(linked, "UNLINK_PAYMENTS", payment)).status()).isEqualTo("AMBIGUOUS");
        assertThat(store.audit().get(0).eventType()).isEqualTo("UNLINK_PAYMENTS");
    }
    @Test void acceptingAnUnpaidInvoiceIsNotAllowed() {
        invoice("100.00"); CaseView row = first();
        assertThatThrownBy(() -> service.resolve(row.id(), action(row, "ACCEPT_VARIANCE"))).isInstanceOf(ApiException.class);
    }
    @Test void noteIsRequiredAndWhitespaceDoesNotCount() {
        invoice("100.00"); payment("P-1", "I-1", "90.00"); CaseView row = first();
        assertThatThrownBy(() -> service.resolve(row.id(), new Resolution(row.revision(), "ACCEPT_VARIANCE", "           ", null))).isInstanceOf(ApiException.class);
    }
    @Test void paymentsCanArriveBeforeTheirInvoices() {
        payment("P-1", "I-1", "100.00"); assertThat(service.summary().unlinkedPaymentCount()).isEqualTo(1);
        invoice("100.00"); assertThat(first().status()).isEqualTo("MATCHED");
    }
    @Test void unknownReferencesAreNotSilentlyMatchedByAmount() {
        invoice("100.00"); payment("P-1", "WRONG-REFERENCE", "100.00");
        assertThat(first().status()).isEqualTo("UNMATCHED"); assertThat(service.summary().unlinkedPaymentCount()).isEqualTo(1);
    }
    @Test void amountIsAStringInTheApiAndMultipartImportWorks() throws Exception {
        var file = new MockMultipartFile("file", "invoice.csv", "text/csv", (IH + "I-1,C-1,Example,100.00,USD,2026-12-01\n").getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/imports/invoices").file(file)).andExpect(status().isOk()).andExpect(jsonPath("$.insertedCount").value(1));
        mvc.perform(get("/api/cases")).andExpect(status().isOk()).andExpect(jsonPath("$[0].amount").value("100.00"));
    }
    @Test void foreignOriginsAndReboundHostnamesAreRejected() throws Exception {
        mvc.perform(post("/api/reconcile").header("Origin", "https://untrusted.example")).andExpect(status().isForbidden());
        mvc.perform(get("/api/summary").with(r -> { r.setServerName("untrusted.example"); return r; })).andExpect(status().isForbidden());
    }
    @Test void localHealthEndpointDoesNotAdvertiseAiOrBankConnections() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.ai").value("not connected"));
    }
}
