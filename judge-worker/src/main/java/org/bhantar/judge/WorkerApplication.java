package org.bhantar.judge;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class WorkerApplication {
    public record TestCase(String id, String input, String expected) {}
    public record Evaluation(int timeLimitMs,int memoryLimitMiB,boolean partialScoring) {}
    public record Job(UUID jobId, UUID submissionId, int attemptNo, UUID leaseToken, String languageProfile, String checkerType,
                      String sourceCode, String sourceSha256, String testManifestSha256, List<TestCase> tests,Evaluation evaluation) {
        public Job(UUID jobId,UUID submissionId,int attemptNo,UUID leaseToken,String languageProfile,String checkerType,String sourceCode,String sourceSha256,String testManifestSha256,List<TestCase> tests){this(jobId,submissionId,attemptNo,leaseToken,languageProfile,checkerType,sourceCode,sourceSha256,testManifestSha256,tests,null);}
    }
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String backend = required("BACKEND_URL").replaceAll("/+$", "") + "/api/v1/internal";
    private final String token = required("WORKER_SHARED_TOKEN");
    private final String workerId = required("WORKER_ID");
    private final SandboxRunner sandbox = new NsjailSandboxRunner();

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--verify-only")) {
            System.setProperty("judge.verify","true");
            NsjailSandboxRunner.verifyHost();
            NsjailSandboxRunner.verifyProfiles();
            System.out.println("Sandbox and all language profiles verified");
            return;
        }
        new WorkerApplication().loop();
    }
    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
    private void loop() throws Exception {
        NsjailSandboxRunner.verifyHost();
        NsjailSandboxRunner.verifyRepositoryProfile();
        boolean allowInsecureLocal = "true".equals(System.getenv("ALLOW_INSECURE_LOCAL_BACKEND"));
        boolean localHttp = allowInsecureLocal &&
            (backend.startsWith("http://host.docker.internal:") || backend.startsWith("http://api:8080/"));
        if (!backend.startsWith("https://") && !localHttp)
            throw new IllegalStateException("BACKEND_URL must use HTTPS");
        while (true) {
            try {
                boolean practice=false;
                boolean interviewCode=false;
                HttpResponse<String> claim = request("/jobs/claim", "POST", "", null);
                if (claim.statusCode() == 204) {
                    claim=request("/runs/claim","POST","",null);
                    practice=true;
                }
                if (claim.statusCode() == 204) {
                    claim=request("/interview-code-runs/claim","POST","",null);
                    interviewCode=true;
                }
                if (claim.statusCode() == 204) { Thread.sleep(2000); continue; }
                if (claim.statusCode() != 200) throw new IllegalStateException("Claim failed: HTTP " + claim.statusCode());
                Job job = json.readValue(claim.body(),Job.class);
                process(job,practice,interviewCode);
            } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
              catch (Exception ex) { System.err.println("Worker cycle failed: " + ex.getClass().getSimpleName()); Thread.sleep(5000); }
        }
    }
    private void process(Job job, boolean practice, boolean interviewCode) throws Exception {
        if (!hash(job.sourceCode().getBytes(StandardCharsets.UTF_8)).equals(job.sourceSha256()))
            throw new IllegalStateException("Source hash mismatch");
        Path folder = Files.createTempDirectory("judge-");
        Files.setPosixFilePermissions(folder,PosixFilePermissions.fromString("rwxr-xr-x"));
        String route=(interviewCode?"/interview-code-runs/":practice?"/runs/":"/jobs/")+job.jobId();
        var heartbeat = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        heartbeat.scheduleAtFixedRate(() -> {
            try {
                HttpResponse<String> reply = request(route + "/heartbeat","POST","",job.leaseToken());
                if (reply.statusCode() != 200) System.err.println("Job lease heartbeat rejected");
            } catch (Exception ex) { System.err.println("Job lease heartbeat failed"); }
        },30,30,java.util.concurrent.TimeUnit.SECONDS);
        try {
            JudgePipeline.Verdict verdict = new JudgePipeline(sandbox).judge(job,folder,practice);
            Map<String,Object> result = new HashMap<>(Map.of("leaseToken",job.leaseToken(),"verdict",verdict.name(),
                "passedTests",verdict.passed(),"totalTests",job.tests().size(),"sourceSha256",job.sourceSha256(),
                "testManifestSha256",job.testManifestSha256(),"workerVersion","judge-worker-0.4.0",
                "cpuMs",0,"wallMs",0,"peakMemoryKiB",0));
            if (verdict.failedTestCase() != null) result.put("failedTestCase",verdict.failedTestCase());
            if (practice||interviewCode) { result.put("actualOutput",verdict.output()); result.put("errorOutput",verdict.error()); }
            HttpResponse<String> response = request(route + "/result","POST",json.writeValueAsString(result),null);
            if (response.statusCode() != 200) throw new IllegalStateException("Result rejected: HTTP " + response.statusCode());
        } finally {
            heartbeat.shutdownNow();
            try (var walk = Files.walk(folder)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> { try { Files.deleteIfExists(path); } catch (Exception ignored) {} });
            }
        }
    }
    private HttpResponse<String> request(String path, String method, String body, UUID lease) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(backend + path)).timeout(Duration.ofSeconds(30))
            .header("X-Worker-Token",token).header("X-Worker-Id",workerId).header("X-Repository-Worker","true").header("X-Assessment-Worker","true").header("Content-Type","application/json");
        if (lease != null) builder.header("X-Lease-Token",lease.toString());
        HttpRequest request = builder.method(method,HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request,HttpResponse.BodyHandlers.ofString());
    }
    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
