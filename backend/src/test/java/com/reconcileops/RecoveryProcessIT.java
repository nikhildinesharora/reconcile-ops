package com.reconcileops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.reconcileops.StreamModels.Source;
import static org.assertj.core.api.Assertions.assertThat;

@Timeout(180)
class RecoveryProcessIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REPORT = "/api/streams/settlements?asOf=2026-12-02";
    @TempDir Path workspace;

    @Test
    void acknowledgedPendingEventsSurviveForcedRestart() throws Exception {
        try (Database database = Database.create()) {
            Path evidence = evidenceDirectory("pending", database.kind());
            List<StreamScenario.Input> inputs = inputs();
            JsonNode queuedEvents;
            JsonNode queuedAudit;
            long firstPid;
            try (Application first = start(database, evidence.resolve("before.log"))) {
                firstPid = first.process.pid();
                enqueue(first, inputs);
                assertQueue(first, 6, 0, 0);
                assertThat(first.get(REPORT).path("currentRecords").asInt()).isZero();
                queuedEvents = first.get("/api/streams/events");
                queuedAudit = first.get("/api/audit");
                assertThat(queuedEvents.size()).isEqualTo(6);
                assertThat(queuedAudit.size()).isEqualTo(6);
                first.kill();
            }
            try (Application restarted = start(database, evidence.resolve("after.log"))) {
                assertThat(restarted.process.pid()).isNotEqualTo(firstPid);
                assertQueue(restarted, 6, 0, 0);
                assertThat(restarted.get("/api/streams/events")).isEqualTo(queuedEvents);
                assertThat(restarted.get("/api/audit")).isEqualTo(queuedAudit);
                assertThat(restarted.get(REPORT).path("currentRecords").asInt()).isZero();
                assertTransportReplays(restarted, inputs);
                assertThat(restarted.get("/api/audit")).isEqualTo(queuedAudit);
                assertThat(restarted.get("/api/streams/events")).isEqualTo(queuedEvents);
                assertThat(restarted.post("/api/streams/drain?limit=100", null, 200))
                    .isEqualTo(JSON.readTree("{\"processed\":5,\"rejected\":1,\"remaining\":0}"));
                assertSettled(restarted);
                writeEvidence(evidence, database.kind(), "pending-after-http-ack", firstPid,
                    restarted.process.pid(), restarted);
            }
        }
    }

    @Test
    void processedEvidenceAndRejectionsSurviveRestartWithoutDoubleCounting() throws Exception {
        try (Database database = Database.create()) {
            Path evidence = evidenceDirectory("processed", database.kind());
            List<StreamScenario.Input> inputs = inputs();
            JsonNode report;
            JsonNode events;
            JsonNode audit;
            long firstPid;
            try (Application first = start(database, evidence.resolve("before.log"))) {
                firstPid = first.process.pid();
                enqueue(first, inputs);
                first.post("/api/streams/drain?limit=100", null, 200);
                assertSettled(first);
                report = first.get(REPORT);
                events = first.get("/api/streams/events");
                audit = first.get("/api/audit");
                first.kill();
            }
            try (Application restarted = start(database, evidence.resolve("after.log"))) {
                assertThat(restarted.process.pid()).isNotEqualTo(firstPid);
                assertSettled(restarted);
                assertThat(restarted.get(REPORT)).isEqualTo(report);
                assertThat(restarted.get("/api/streams/events")).isEqualTo(events);
                assertThat(restarted.get("/api/audit")).isEqualTo(audit);
                assertTransportReplays(restarted, inputs);
                assertThat(restarted.post("/api/streams/drain?limit=100", null, 200))
                    .isEqualTo(JSON.readTree("{\"processed\":0,\"rejected\":0,\"remaining\":0}"));
                assertThat(restarted.get("/api/streams/events")).isEqualTo(events);
                assertThat(restarted.get("/api/audit")).isEqualTo(audit);

                ObjectNode changed = inputs.get(0).envelope().deepCopy();
                ((ObjectNode) changed.get("payload")).put("amount_minor", 9999);
                restarted.post("/api/streams/events/ledger", changed, 409);
                assertThat(restarted.get("/api/streams/events")).isEqualTo(events);
                assertThat(restarted.get("/api/audit")).isEqualTo(audit);

                // New transport IDs are accepted, but the same business revisions must not add money.
                for (StreamScenario.Input input : inputs.subList(0, 5)) {
                    ObjectNode replay = input.envelope().deepCopy();
                    replay.put("event_id", "new-" + replay.path("event_id").asText());
                    restarted.post(route(input.source()), replay, 202);
                }
                assertThat(restarted.post("/api/streams/drain?limit=100", null, 200))
                    .isEqualTo(JSON.readTree("{\"processed\":5,\"rejected\":0,\"remaining\":0}"));
                assertQueue(restarted, 0, 10, 1);
                assertThat(restarted.get(REPORT)).isEqualTo(report);
                assertThat(restarted.get("/api/streams/events?status=REJECTED").size()).isEqualTo(1);
                writeEvidence(evidence, database.kind(), "after-committed-drain", firstPid,
                    restarted.process.pid(), restarted);
            }
        }
    }

    private static List<StreamScenario.Input> inputs() {
        List<StreamScenario.Input> result = new ArrayList<>();
        for (Source source : List.of(Source.LEDGER, Source.PROCESSOR)) {
            long fee = source == Source.PROCESSOR ? 300 : 0;
            result.add(new StreamScenario.Input(source, StreamScenario.envelope(JSON,
                source.name().toLowerCase(Locale.ROOT) + "-charge",
                StreamScenario.movement(JSON, "capture", "PAY-RECOVERY", "CHARGE", "BATCH-RECOVERY",
                    10000, fee, "USD", "2026-11-27T12:00:00Z"))));
        }
        for (Source source : List.of(Source.LEDGER, Source.PROCESSOR)) {
            result.add(new StreamScenario.Input(source, StreamScenario.envelope(JSON,
                source.name().toLowerCase(Locale.ROOT) + "-refund",
                StreamScenario.movement(JSON, "refund", "PAY-RECOVERY", "REFUND", "BATCH-RECOVERY",
                    2000, 0, "USD", "2026-11-27T13:00:00Z"))));
        }
        result.add(new StreamScenario.Input(Source.BANK, StreamScenario.envelope(JSON, "bank-settlement",
            JSON.createObjectNode().put("settlement_id", "settlement").put("batch_id", "BATCH-RECOVERY")
                .put("net_minor", 7700).put("currency", "USD").put("settled_on", "2026-12-01").put("revision", 1))));
        result.add(new StreamScenario.Input(Source.PROCESSOR, StreamScenario.envelope(JSON, "invalid-amount",
            StreamScenario.movement(JSON, "bad", "PAY-BAD", "CHARGE", "BATCH-BAD", 100, 0,
                "USD", "2026-11-27T12:00:00Z").put("amount_minor", 100.01))));
        return result;
    }

    private static String route(Source source) {
        return "/api/streams/events/" + source.name().toLowerCase(Locale.ROOT);
    }

    private static void enqueue(Application app, List<StreamScenario.Input> inputs) throws Exception {
        for (StreamScenario.Input input : inputs) {
            JsonNode receipt = app.post(route(input.source()), input.envelope(), 202);
            assertThat(receipt.path("status").asText()).isEqualTo("PENDING");
            assertThat(receipt.path("replayed").asBoolean()).isFalse();
        }
    }

    private static void assertTransportReplays(Application app, List<StreamScenario.Input> inputs) throws Exception {
        JsonNode before = app.get("/api/streams/events");
        for (StreamScenario.Input input : inputs) {
            JsonNode receipt = app.post(route(input.source()), input.envelope(), 202);
            assertThat(receipt.path("replayed").asBoolean()).isTrue();
            JsonNode original = null;
            for (JsonNode event : before) {
                if (event.path("source").asText().equals(input.source().name())
                    && event.path("externalId").asText().equals(input.envelope().path("event_id").asText())) original = event;
            }
            assertThat(original).isNotNull();
            assertThat(receipt.path("id")).isEqualTo(original.path("id"));
            assertThat(receipt.path("status")).isEqualTo(original.path("status"));
        }
    }

    private static void assertQueue(Application app, int pending, int processed, int rejected) throws Exception {
        JsonNode queue = app.get("/api/streams/queue");
        assertThat(queue.path("pending").asInt()).isEqualTo(pending);
        assertThat(queue.path("processed").asInt()).isEqualTo(processed);
        assertThat(queue.path("rejected").asInt()).isEqualTo(rejected);
    }

    private static void assertSettled(Application app) throws Exception {
        assertQueue(app, 0, 5, 1);
        JsonNode report = app.get(REPORT);
        assertThat(report.path("currentRecords").asInt()).isEqualTo(5);
        assertThat(report.path("matchedBatches").asInt()).isEqualTo(1);
        assertThat(report.path("openBatches").asInt()).isZero();
        assertThat(report.path("batches").size()).isEqualTo(1);
        JsonNode batch = report.path("batches").get(0);
        assertThat(batch.path("batchId").asText()).isEqualTo("BATCH-RECOVERY");
        assertThat(batch.path("status").asText()).isEqualTo("MATCHED");
        assertThat(batch.path("expectedNetMinor").asText()).isEqualTo("7700");
        assertThat(batch.path("bankNetMinor").asText()).isEqualTo("7700");
        assertThat(batch.path("varianceMinor").asText()).isEqualTo("0");
        JsonNode rejected = app.get("/api/streams/events?status=REJECTED");
        assertThat(rejected.size()).isEqualTo(1);
        assertThat(rejected.get(0).path("attempts").asInt()).isEqualTo(1);
        assertThat(rejected.get(0).path("errorMessage").asText()).contains("integer");
        assertThat(rejected.get(0).path("payload").asText()).contains("100.01");
    }

    private static Path evidenceDirectory(String scenario, String kind) throws IOException {
        Path root = Path.of(System.getProperty("recovery.output")).toAbsolutePath();
        return Files.createDirectories(root.resolve(kind + "-" + scenario + "-" + UUID.randomUUID()));
    }

    private static void writeEvidence(Path directory, String database, String boundary, long beforePid,
                                      long afterPid, Application app) throws Exception {
        ObjectNode result = JSON.createObjectNode().put("verified_at", Instant.now().toString())
            .put("database", database).put("synthetic", true).put("passed", true)
            .put("crash_boundary", boundary).put("before_pid", beforePid).put("after_pid", afterPid)
            .put("scope", "Application process forcibly terminated after a completed HTTP response; not a database crash, power loss, or mid-transaction interruption.");
        result.set("queue", app.get("/api/streams/queue"));
        result.set("settlement_report", app.get(REPORT));
        result.put("audit_events", app.get("/api/audit").size());
        JSON.writerWithDefaultPrettyPrinter().writeValue(directory.resolve("evidence.json").toFile(), result);
    }

    private Application start(Database database, Path log) throws Exception {
        Path jar = Path.of(System.getProperty("recovery.jar")).toAbsolutePath();
        assertThat(jar).isRegularFile();
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        String context = "/recovery-" + UUID.randomUUID();
        String java = Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        ProcessBuilder builder = new ProcessBuilder(java, "-jar", jar.toString(),
            "--spring.config.location=classpath:/application.properties", "--server.address=127.0.0.1",
            "--server.port=" + port, "--server.servlet.context-path=" + context,
            "--reconcile.seed-demo=false", "--debug=false", "--logging.level.root=WARN");
        builder.directory(workspace.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        // Inherited Spring/JVM overrides must not redirect a child into a real workspace.
        builder.environment().keySet().removeIf(name -> name.toUpperCase(Locale.ROOT).startsWith("SPRING_")
            || Set.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS").contains(name.toUpperCase(Locale.ROOT)));
        builder.environment().remove("DB_URL");
        builder.environment().put("DB_USER", database.user());
        builder.environment().put("DB_PASSWORD", database.password());
        if (database.url() != null) builder.environment().put("DB_URL", database.url());
        Application app = new Application(builder.start(), URI.create("http://127.0.0.1:" + port + context), log);
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (System.nanoTime() < deadline && app.process.isAlive()) {
                try {
                    if (app.get("/api/health").path("status").asText().equals("ok")) return app;
                } catch (IOException ignored) {
                    // Poll readiness of this isolated child, never an existing development server.
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Recovery application did not become ready. Log: " + Files.readString(log));
        } catch (Throwable failure) {
            app.close();
            throw failure;
        }
    }

    static URI validateRecoveryDatabaseUrl(String value) {
        if (!value.startsWith("jdbc:postgresql://")) throw new IllegalArgumentException("Recovery requires a PostgreSQL JDBC URL.");
        URI uri = URI.create(value.substring("jdbc:".length()));
        if (uri.getHost() == null || !Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost())
            || !"/reconcile_recovery_test".equals(uri.getPath()) || uri.getUserInfo() != null
            || uri.getRawQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Use a loopback PostgreSQL database named reconcile_recovery_test without URL options or credentials.");
        }
        return uri;
    }

    private record Database(String kind, String url, String user, String password, Connection admin,
                            String schema) implements AutoCloseable {
        static Database create() throws Exception {
            String baseUrl = System.getenv("RECOVERY_DB_URL");
            if (baseUrl == null || baseUrl.isBlank()) return new Database("h2-file-default", null, "sa", "", null, null);
            validateRecoveryDatabaseUrl(baseUrl);
            String user = System.getenv("RECOVERY_DB_USER");
            String password = System.getenv("RECOVERY_DB_PASSWORD");
            if (user == null || password == null) throw new IllegalArgumentException("Set dedicated RECOVERY_DB_USER and RECOVERY_DB_PASSWORD.");
            Connection admin = DriverManager.getConnection(baseUrl, user, password);
            String schema = "recovery_" + UUID.randomUUID().toString().replace("-", "");
            try (var statement = admin.createStatement()) {
                statement.execute("CREATE SCHEMA " + schema);
            } catch (Exception failure) {
                admin.close();
                throw failure;
            }
            return new Database("postgresql", baseUrl + "?currentSchema=" + schema, user, password, admin, schema);
        }

        @Override public void close() throws Exception {
            if (admin == null) return;
            try (admin; var statement = admin.createStatement()) {
                if (!schema.matches("recovery_[a-f0-9]{32}")) throw new IllegalStateException("Refusing to drop an unexpected schema.");
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private static final class Application implements AutoCloseable {
        private final Process process;
        private final URI base;
        private final Path log;
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

        private Application(Process process, URI base, Path log) {
            this.process = process; this.base = base; this.log = log;
        }

        JsonNode get(String path) throws Exception { return request("GET", path, null, 200); }
        JsonNode post(String path, JsonNode body, int status) throws Exception { return request("POST", path, body, status); }

        private JsonNode request(String method, String path, JsonNode body, int status) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("%s %s: %s (log %s)", method, path, response.body(), log).isEqualTo(status);
            return JSON.readTree(response.body());
        }

        void kill() throws InterruptedException {
            if (!process.isAlive()) return;
            process.destroyForcibly();
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).as("Child process must terminate before restart").isTrue();
            assertThat(process.isAlive()).isFalse();
        }

        @Override public void close() throws InterruptedException { kill(); }
    }
}
