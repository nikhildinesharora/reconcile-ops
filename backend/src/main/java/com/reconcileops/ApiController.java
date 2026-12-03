package com.reconcileops;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import static com.reconcileops.Models.*;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final CsvImportService imports;
    private final ReconciliationService reconciliation;
    private final WorkspaceStore store;
    public ApiController(CsvImportService imports, ReconciliationService reconciliation, WorkspaceStore store) {
        this.imports = imports; this.reconciliation = reconciliation; this.store = store;
    }
    @GetMapping("/health") public Map<String,String> health() {
        return Map.of("status", "ok", "scope", "single-reviewer local prototype", "ai", "not connected");
    }
    @GetMapping("/cases") public List<CaseView> cases() { return reconciliation.cases(); }
    @GetMapping("/summary") public Summary summary() { return reconciliation.summary(); }
    @GetMapping("/payments") public List<PaymentView> payments() { return reconciliation.payments(); }
    @GetMapping("/imports") public List<ImportResult> imports() { return store.imports(); }
    @GetMapping("/audit") public List<AuditView> audit() { return store.audit(); }
    @GetMapping("/templates/{kind}") public ResponseEntity<Resource> template(@PathVariable String kind) {
        if (!List.of("invoices", "payments").contains(kind)) throw new ApiException(400, "Choose invoices or payments.");
        return ResponseEntity.ok().header("Content-Type", "text/csv; charset=utf-8")
            .header("Content-Disposition", "attachment; filename=synthetic-" + kind + ".csv")
            .body(new ClassPathResource("samples/" + kind + ".csv"));
    }
    @PostMapping("/reconcile") public Summary reconcile() { return reconciliation.reconcile(); }
    @PostMapping("/cases/{id}/resolve") public CaseView resolve(@PathVariable String id, @Valid @RequestBody Resolution request) {
        return reconciliation.resolve(id, request);
    }
    @PostMapping("/imports/{kind}") public ImportResult upload(@PathVariable String kind, @RequestParam("file") MultipartFile file) throws IOException {
        return imports.importCsv(kind, file.getOriginalFilename(), file.getBytes());
    }
}

@RestControllerAdvice
class ApiErrorHandler {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> application(ApiException e) {
        return ResponseEntity.status(e.status).body(Map.of("message", e.getMessage(), "issues", e.issues));
    }
    @ExceptionHandler({MethodArgumentNotValidException.class, org.springframework.http.converter.HttpMessageNotReadableException.class})
    ResponseEntity<?> invalid(Exception e) {
        return ResponseEntity.badRequest().body(Map.of("message", "Review action, revision, and a 10-1,000 character note are required.", "issues", List.of()));
    }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooLarge(Exception e) {
        return ResponseEntity.status(413).body(Map.of("message", "Import a CSV file no larger than 2 MB.", "issues", List.of()));
    }
}
