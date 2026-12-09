# RelayQueue verification

Maven package with Java 21: BUILD SUCCESS.

HTTP smoke test using real PostgreSQL 17.5, a local demo receiver, and a Spring Boot process restart (retry base set to 1.6 seconds in the test harness):

```text
PASS: missing event → 404, invalid input → 400, oversized payload → 413
PASS: one event survived across an app restart; 503 → 503 → 204; delivered replay → 409
PASS: exhausted all three attempts; replay delivered and kept prior history
PASS: permanent 400 stops retries immediately
```

Compose YAML parsed and its API port is loopback-only. Docker was unavailable on the test computer, so the Compose build and Windows setup were not run.
