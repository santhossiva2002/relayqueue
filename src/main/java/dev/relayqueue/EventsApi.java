package dev.relayqueue;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/events")
class EventsApi {
    private final JdbcTemplate db;

    EventsApi(JdbcTemplate db) { this.db = db; }

    @PostMapping
    ResponseEntity<Map<String, Object>> enqueue(@RequestBody JsonNode payload) {
        if (!payload.isObject() || !payload.path("type").isTextual()
                || payload.path("type").asText().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide an event object with a nonempty type");
        }
        String json = payload.toString();
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 65536) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Payload exceeds 64 KiB");
        }
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO events (id, payload) VALUES (?, CAST(? AS jsonb))", id, json);
        return ResponseEntity.accepted()
                .location(URI.create("/events/" + id))
                .body(Map.of("id", id, "status", "PENDING"));
    }

    @GetMapping("/{id}")
    @Transactional
    Map<String, Object> detail(@PathVariable UUID id) {
        var rows = db.queryForList("""
                SELECT id, status, cycle, tried, due_at, created_at
                FROM events WHERE id = ? FOR SHARE
                """, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown event");
        List<Map<String, Object>> attempts = db.queryForList("""
                SELECT cycle, attempt_no, attempted_at, outcome, http_status
                FROM attempts WHERE event_id = ? ORDER BY cycle, attempt_no
                """, id);
        rows.getFirst().put("attempts", attempts);
        return rows.getFirst();
    }

    @PostMapping("/{id}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    void replay(@PathVariable UUID id) {
        int updated = db.update("""
                UPDATE events SET status='PENDING', cycle=cycle+1, tried=0, due_at=clock_timestamp()
                WHERE id=? AND status='FAILED'
                """, id);
        if (updated == 0) {
            boolean exists = Boolean.TRUE.equals(db.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM events WHERE id=?)", Boolean.class, id));
            if (!exists) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown event");
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only failed events may be replayed");
        }
    }
}
