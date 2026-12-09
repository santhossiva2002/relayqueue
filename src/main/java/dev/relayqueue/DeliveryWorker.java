package dev.relayqueue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class DeliveryWorker {
    private final JdbcTemplate db;
    private final URI target;
    private final long retryMs;
    private final int max;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    DeliveryWorker(JdbcTemplate db, @Value("${relay.receiver}") URI target,
                   @Value("${relay.retry-ms}") long retryMs, @Value("${relay.max-attempts}") int max) {
        if (retryMs < 1 || retryMs > 60000 || max < 1 || max > 8)
            throw new IllegalArgumentException("Invalid retry configuration");
        this.db = db;
        this.target = target;
        this.retryMs = retryMs;
        this.max = max;
    }

    record Job(UUID id, String payload, int cycle, int tried) {}
    record Result(String outcome, Integer status, boolean retryable) {}

    @Scheduled(fixedDelayString = "${relay.poll-ms}")
    @Transactional
    public void deliverOne() {
        // The row stays locked until the outcome commits. Other workers skip it.
        var jobs = db.query("""
                SELECT id, payload::text, cycle, tried FROM events
                WHERE status='PENDING' AND due_at <= clock_timestamp()
                ORDER BY due_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new Job(rs.getObject(1, UUID.class), rs.getString(2),
                                         rs.getInt(3), rs.getInt(4)));
        if (jobs.isEmpty()) return;
        Job job = jobs.getFirst();
        int attempt = job.tried() + 1;
        Result result = deliver(job);
        String status = result.outcome().equals("DELIVERED") ? "DELIVERED"
                : result.retryable() && attempt < max ? "PENDING" : "FAILED";
        long delay = status.equals("PENDING") ? retryMs * (1L << (attempt - 1)) : 0;
        db.update("""
                INSERT INTO attempts(event_id, cycle, attempt_no, outcome, http_status)
                VALUES (?,?,?,?,?)
                """, job.id(), job.cycle(), attempt, result.outcome(), result.status());
        db.update("""
                UPDATE events SET tried=?,status=?,
                    due_at=clock_timestamp() + CAST(? AS bigint) * interval '1 millisecond'
                WHERE id=?
                """, attempt, status, delay, job.id());
    }

    private Result deliver(Job job) {
        var request = HttpRequest.newBuilder(target)
                .timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json")
                .header("X-Relay-Event-Id", job.id().toString())
                .POST(HttpRequest.BodyPublishers.ofString(job.payload())).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var ignored = response.body()) {
                int code = response.statusCode();
                if (code >= 200 && code < 300) return new Result("DELIVERED", code, false);
                return new Result("HTTP_ERROR", code, code == 408 || code == 429 || (code >= 500 && code < 600));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Worker interrupted before committing the attempt", e);
        } catch (IOException e) {
            return new Result("NETWORK_ERROR", null, true);
        }
    }
}
