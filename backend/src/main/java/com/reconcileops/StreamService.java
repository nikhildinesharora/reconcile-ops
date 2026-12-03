package com.reconcileops;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.apache.commons.csv.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.Gauge;
import java.io.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import static com.reconcileops.StreamModels.*;
import com.reconcileops.StreamModels.Record;

@Service
public class StreamService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final WorkspaceStore workspace;
    private final MeterRegistry meters;
    public StreamService(JdbcTemplate jdbc, ObjectMapper mapper, WorkspaceStore workspace, MeterRegistry meters) {
        this.jdbc = jdbc; this.mapper = mapper; this.workspace = workspace; this.meters=meters;
        for (String state:List.of("PENDING","PROCESSED","REJECTED")) Gauge.builder("reconcile.stream.inbox",this,s -> s.count(state)).tag("state",state).register(meters);
    }
    @Transactional
    public Receipt enqueue(Source source, JsonNode envelope) {
        workspace.lock();
        if (!envelope.isObject() || !envelope.path("schema_version").isIntegralNumber() || !envelope.path("schema_version").canConvertToInt() || envelope.path("schema_version").intValue() != 1)
            throw new ApiException(400,"schema_version must be the integer 1.");
        String external = StreamNormalizer.text(envelope, "event_id", false);
        if (!envelope.path("payload").isObject()) throw new ApiException(400,"payload must be an object.");
        String payload = workspace.json(canonical(envelope.get("payload")));
        if (payload.getBytes(StandardCharsets.UTF_8).length > 32_768) throw new ApiException(413,"Event payload exceeds 32 KiB.");
        String checksum = CsvImportService.digest(payload.getBytes(StandardCharsets.UTF_8));
        var previous = jdbc.query("SELECT id, checksum, status FROM event_inbox WHERE source=? AND external_id=?",
            (r,n) -> new String[]{r.getString(1),r.getString(2),r.getString(3)},source.name(),external);
        if (!previous.isEmpty()) {
            String[] row = previous.get(0);
            if (!row[1].equals(checksum)) throw new ApiException(409,"This source/event_id already exists with a different payload. Original evidence was preserved.");
            return new Receipt(row[0],source,external,row[2],true);
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO event_inbox(id,source,external_id,checksum,payload,status,error_message,received_at) VALUES (?,?,?,?,?,'PENDING','',?)",
            id,source.name(),external,checksum,payload,Instant.now().toString());
        workspace.audit("STREAM_ENQUEUED",id,"Queued synthetic " + source.name().toLowerCase() + " event " + external,Map.of("source",source,"eventId",external,"checksum",checksum));
        return new Receipt(id,source,external,"PENDING",false);
    }
    @Transactional
    public DrainResult drain(int limit) {
        if (limit < 1 || limit > 1000) throw new ApiException(400,"Drain between 1 and 1,000 events per request.");
        workspace.lock();
        Timer.Sample timer=Timer.start(meters);
        var pending = jdbc.query("SELECT * FROM event_inbox WHERE status='PENDING' ORDER BY sequence_id LIMIT ?", (r,n) -> inbox(r),limit);
        int processed=0, rejected=0;
        for (InboxEvent event : pending) {
            try {
                Record record = StreamNormalizer.parse(event.id(),event.source(),read(event.payload()));
                String normalized = workspace.json(record);
                List<String> existing = jdbc.query("SELECT normalized FROM financial_record WHERE source=? AND natural_key=? AND revision=?",
                    (r,n) -> r.getString(1),record.source().name(),record.key(),record.revision());
                if (!existing.isEmpty()) {
                    Record previous = decode(existing.get(0));
                    Record comparable = new Record(previous.eventId(), record.source(), record.key(), record.paymentId(),record.kind(),record.batchId(),record.currency(),record.amountMinor(),record.feeMinor(),record.occurredAt(),record.revision(),record.status(),record.memo());
                    if (!previous.equals(comparable)) throw new ApiException(409,"Conflicting payload for the same source, natural key, and revision.");
                } else {
                    if (record.source() == Source.PROCESSOR) validateTransition(record);
                    jdbc.update("INSERT INTO financial_record VALUES (?,?,?,?,?)",event.id(),record.source().name(),record.key(),record.revision(),normalized);
                }
                complete(event,"PROCESSED","");
                workspace.audit("STREAM_PROCESSED",event.id(),"Processed " + event.externalId(),Map.of("record",record,"businessReplay",!existing.isEmpty()));
                processed++;
            } catch (ApiException e) {
                complete(event,"REJECTED",e.getMessage());
                workspace.audit("STREAM_REJECTED",event.id(),"Rejected " + event.externalId(),Map.of("reason",e.getMessage(),"source",event.source(),"payload",read(event.payload())));
                rejected++;
            }
        }
        timer.stop(meters.timer("reconcile.stream.drain"));
        return new DrainResult(processed,rejected,count("PENDING"));
    }
    private void complete(InboxEvent event, String state, String error) {
        jdbc.update("UPDATE event_inbox SET status=?,error_message=?,attempts=attempts+1,processed_at=? WHERE id=?",
            state,error,Instant.now().toString(),event.id());
    }
    private void validateTransition(Record incoming) {
        List<Record> history = jdbc.query("SELECT normalized FROM financial_record WHERE source='PROCESSOR' AND natural_key=?",(r,n) -> decode(r.getString(1)),incoming.key());
        for (Record existing : history) {
            if (!existing.paymentId().equals(incoming.paymentId()) || existing.kind()!=incoming.kind()
                || !existing.currency().equals(incoming.currency()) || !existing.batchId().equals(incoming.batchId())
                || existing.amountMinor()!=incoming.amountMinor())
                throw new ApiException(409,"Processor revisions cannot rewrite the movement identity or principal. Use an explicit correction adapter.");
            Record earlier = existing.revision() < incoming.revision() ? existing : incoming;
            Record later = existing.revision() < incoming.revision() ? incoming : existing;
            if (!earlier.status().equals(later.status()) && !earlier.status().equals("PENDING"))
                throw new ApiException(409,"Processor terminal state cannot regress or change at a later revision.");
        }
    }
    @Transactional
    public Receipt retry(String id, String note) {
        if (note == null || note.strip().length() < 10 || note.length() > 1000) throw new ApiException(400,"A 10-1,000 character retry reason is required.");
        workspace.lock();
        var rows = jdbc.query("SELECT * FROM event_inbox WHERE id=?",(r,n) -> inbox(r),id);
        if (rows.isEmpty()) throw new ApiException(404,"Event was not found.");
        InboxEvent row = rows.get(0);
        if (!row.status().equals("REJECTED")) throw new ApiException(409,"Only rejected events can be retried.");
        jdbc.update("UPDATE event_inbox SET status='PENDING',error_message='',processed_at=NULL WHERE id=?",id);
        workspace.audit("STREAM_RETRY",id,"Requeued " + row.externalId(),Map.of("before",row,"note",note.strip()));
        return new Receipt(id,row.source(),row.externalId(),"PENDING",false);
    }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Report report(LocalDate asOf) {
        var records = jdbc.query("SELECT normalized FROM financial_record ORDER BY source,natural_key,revision",(r,n) -> decode(r.getString(1)));
        return meters.timer("reconcile.settlement.compute").record(() -> SettlementEngine.reconcile(records,asOf));
    }
    @Transactional(readOnly=true)
    public List<InboxEvent> events() { return events(null); }
    @Transactional(readOnly=true)
    public List<InboxEvent> events(String status) {
        if (status == null) return jdbc.query("SELECT * FROM event_inbox ORDER BY sequence_id DESC LIMIT 250",(r,n) -> inbox(r));
        if (!Set.of("PENDING","PROCESSED","REJECTED").contains(status)) throw new ApiException(400,"Unknown inbox state.");
        return jdbc.query("SELECT * FROM event_inbox WHERE status=? ORDER BY sequence_id DESC LIMIT 250",(r,n) -> inbox(r),status);
    }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Integer> queue() { return Map.of("pending",count("PENDING"),"processed",count("PROCESSED"),"rejected",count("REJECTED")); }
    private int count(String state) { return jdbc.queryForObject("SELECT COUNT(*) FROM event_inbox WHERE status=?",Integer.class,state); }
    @Transactional
    public List<Receipt> demo() {
        List<Receipt> receipts = new ArrayList<>();
        for (StreamScenario.Input event : StreamScenario.events(mapper)) receipts.add(enqueue(event.source(),event.envelope()));
        try (InputStream in = new org.springframework.core.io.ClassPathResource("samples/bank-settlements.csv").getInputStream()) {
            receipts.addAll(importBank(in.readAllBytes()));
        } catch (IOException e) { throw new IllegalStateException("Synthetic bank sample is unavailable",e); }
        return receipts;
    }
    @Transactional
    public List<Receipt> importBank(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 2*1024*1024) throw new ApiException(400,"Choose a nonempty UTF-8 bank CSV up to 2 MiB.");
        List<JsonNode> staged = new ArrayList<>();
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            try (CSVParser csv = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW).get().parse(new StringReader(text))) {
                Set<String> required = Set.of("event_id","settlement_id","batch_id","currency","net_minor","settled_on","revision","memo");
                if (!required.equals(new HashSet<>(csv.getHeaderNames())) || csv.getHeaderNames().size()!=required.size()) throw new ApiException(400,"Bank CSV headers do not match the sample contract.");
                for (CSVRecord row : csv) {
                    if (staged.size() == 5000 || !row.isConsistent()) throw new ApiException(400,"Bank CSV supports at most 5,000 consistent records.");
                    ObjectNode payload = mapper.createObjectNode();
                    for (String field : required) if (!field.equals("event_id")) {
                        String value = row.get(field);
                        if (Set.of("net_minor","revision").contains(field) && value.matches("-?(0|[1-9][0-9]{0,15})")) payload.put(field,Long.parseLong(value));
                        else payload.put(field,value);
                    }
                    staged.add(mapper.createObjectNode().put("schema_version",1).put("event_id",row.get("event_id")).set("payload",payload));
                }
            }
        } catch (IOException | IllegalArgumentException | UncheckedIOException e) { throw new ApiException(400,"Bank CSV could not be parsed. No records were saved."); }
        if (staged.isEmpty()) throw new ApiException(400,"Bank CSV contains no data records.");
        List<Receipt> receipts = new ArrayList<>();
        for (JsonNode event : staged) receipts.add(enqueue(Source.BANK,event));
        return receipts;
    }
    private InboxEvent inbox(java.sql.ResultSet r) throws java.sql.SQLException {
        return new InboxEvent(r.getString("id"),Source.valueOf(r.getString("source")),r.getString("external_id"),r.getString("status"),
            r.getString("error_message"),r.getInt("attempts"),r.getString("received_at"),r.getString("processed_at"),r.getString("payload"));
    }
    private Record decode(String json) {
        try { return mapper.readValue(json,Record.class); } catch (IOException e) { throw new IllegalStateException("Stored normalized record could not be read",e); }
    }
    private JsonNode read(String json) {
        try { return mapper.readTree(json); } catch (IOException e) { throw new IllegalStateException("Stored payload could not be read",e); }
    }
    private JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            ObjectNode sorted = mapper.createObjectNode();
            TreeSet<String> names = new TreeSet<>(); node.fieldNames().forEachRemaining(names::add);
            names.forEach(name -> sorted.set(name,canonical(node.get(name)))); return sorted;
        }
        if (node.isArray()) { ArrayNode array=mapper.createArrayNode(); node.forEach(child -> array.add(canonical(child))); return array; }
        return node;
    }
}
