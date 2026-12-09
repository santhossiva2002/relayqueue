# RelayQueue

Java 21 + Spring Boot + PostgreSQL. RelayQueue accepts an event, saves it before responding, and delivers it in the background to a receiver. This is a local portfolio demo, not a hosted webhook platform.

## Start on Windows

Open Docker Desktop. In PowerShell, open this extracted folder and run:

```powershell
docker compose up -d --build
docker compose ps
py -3 demo/smoke.py --restart
```

The smoke test waits for the API, submits isolated events and restarts only RelayQueue's app container once. It leaves the database and receiver running. If Python is unavailable, submit the sample below and check the result with PowerShell. The app listens at http://127.0.0.1:8090. It does not use CommerceFlow's ports or volumes. To stop, run `docker compose down` (without `-v` to preserve event history).

## Try one event

```powershell
$event = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8090/events' -ContentType 'application/json' -Body '{"type":"invoice.paid","demo_failures":2}'
Invoke-RestMethod "http://127.0.0.1:8090/events/$($event.id)" | ConvertTo-Json -Depth 5
```

Run the second line again after about 15 seconds. You should see `DELIVERED` and HTTP results `503, 503, 204`. Write `demo_failures:3` instead to exhaust retries; once it reports `FAILED`, POST to `/events/{id}/replay` and check the same event. The next attempt succeeds, and the old attempts remain under cycle 1.

| API | Behavior |
| --- | --- |
| POST /events | Requires a JSON object with a nonempty string `type`; returns 202 and an event ID after saving. |
| GET /events/{id} | Returns status and ordered attempt history; 404 if unknown. |
| POST /events/{id}/replay | Starts a fresh cycle on a failed event; 409 if not failed. |

## How it works

- Flyway creates the event queue and attempt tables. PostgreSQL stores the next delivery time, so an app restart does not erase pending work.
- The worker uses `FOR UPDATE SKIP LOCKED` so two workers do not process the same row concurrently. It records the attempt and new event state in one transaction.
- The worker retries network failures, HTTP 408/429 and 5xx responses. It allows up to three attempts per cycle, with default waits of 4 and 8 seconds. Other non-2xx responses end the cycle immediately.
- Delivery is **at least once**, not exactly once: a receiver might process the request just before the worker crashes or the response is lost. The stable `X-Relay-Event-Id` lets the receiver deduplicate. Attempt history records committed outcomes; a crash before commit can leave an outbound call unrecorded.
- The small demo keeps a database lock open during a bounded HTTP call. For higher throughput, I'd claim a short-lived lease and release the transaction before doing network I/O. I'd also implement jitter and respect Retry-After on a real integration.

## Scope

The demo API is published to loopback only. A trusted operator sets the single receiver at startup; clients cannot submit callback URLs. The test receiver and database are not published. No redirects are followed. The Compose password is only a local fixture. Do not expose this API on a public network; it has no tenant authentication, signing, or operational retention limits.

## In an interview

Explain why 202 means *saved*, not *delivered*. Then show the retry history and explain why keeping the same event ID matters if a response is lost. Try the restart demo before putting the project on your resume.
