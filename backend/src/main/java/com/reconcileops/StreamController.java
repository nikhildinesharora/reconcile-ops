package com.reconcileops;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import static com.reconcileops.StreamModels.*;

@RestController
@RequestMapping("/api/streams")
public class StreamController {
    private final StreamService service;
    public StreamController(StreamService service) { this.service = service; }
    @PostMapping("/events/{source}") @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public Receipt enqueue(@PathVariable String source, @RequestBody JsonNode envelope) {
        Source parsed;
        try { parsed=Source.valueOf(source.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new ApiException(400,"Choose ledger, processor, or bank."); }
        return service.enqueue(parsed,envelope);
    }
    @PostMapping("/drain") public DrainResult drain(@RequestParam(defaultValue="1000") int limit) { return service.drain(limit); }
    @PostMapping("/demo") public List<Receipt> demo() { return service.demo(); }
    @PostMapping("/events/{id}/retry") public Receipt retry(@PathVariable String id,@RequestBody Retry retry) { return service.retry(id,retry.note()); }
    @GetMapping("/events") public List<InboxEvent> events(@RequestParam(required=false) String status) { return service.events(status); }
    @GetMapping("/queue") public Map<String,Integer> queue() { return service.queue(); }
    @GetMapping("/settlements") public Report report(@RequestParam(required=false) LocalDate asOf) { return service.report(asOf == null ? LocalDate.now(ZoneOffset.UTC) : asOf); }
    @PostMapping("/bank-csv") public List<Receipt> bank(@RequestParam("file") MultipartFile file) throws IOException { return service.importBank(file.getBytes()); }
    @GetMapping("/bank-sample") public ResponseEntity<ClassPathResource> sample() {
        return ResponseEntity.ok().header("Content-Type","text/csv; charset=utf-8").header("Content-Disposition","attachment; filename=synthetic-bank.csv").body(new ClassPathResource("samples/bank-settlements.csv"));
    }
}
