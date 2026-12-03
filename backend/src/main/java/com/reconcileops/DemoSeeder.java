package com.reconcileops;

import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="reconcile.seed-demo", havingValue="true", matchIfMissing=true)
public class DemoSeeder implements CommandLineRunner {
    private final WorkspaceStore store;
    private final CsvImportService imports;
    public DemoSeeder(WorkspaceStore store, CsvImportService imports) { this.store = store; this.imports = imports; }
    @Override public void run(String... args) throws Exception {
        if (!store.invoices().isEmpty() || !store.payments().isEmpty()) return;
        imports.importCsv("invoices", "synthetic-invoices.csv", new ClassPathResource("samples/invoices.csv").getContentAsByteArray());
        imports.importCsv("payments", "synthetic-payments.csv", new ClassPathResource("samples/payments.csv").getContentAsByteArray());
    }
}
