# k6 Load and Contention Benchmark Report

Measured locally against the full Docker Compose stack (`villagov-api` on Java 21 / Spring Boot 3.4.5 with JWT auth and Redis `TokenStateService`, `postgres:16-alpine`, `redis:7-alpine`) with `grafana/k6` running on the shared `villagov_default` bridge network (`BASE_URL=http://villagov-api:8080`, `VILLAGOV_RATE_LIMIT_ENABLED=false`, `VILLAGOV_SEED_ENABLED=false`).

## 1. Peak Weekend Contention (`k6/peak_weekend_contention.js`)

**Scenario:** 100 virtual users send `POST /api/v1/reservations/holds` simultaneously for the same Sapanca bungalow and the same 2-night weekend (`2027-07-10` to `2027-07-12`), each with a unique `Idempotency-Key`.

| Metric | Measured Result | Threshold | Status |
|---|---|---|---|
| Holds created (`201 Created`) | `1` | `count == 1` | Pass |
| Overlap conflicts (`409 DATE_RANGE_UNAVAILABLE`) | `99` | `count == 99` | Pass |
| Unexpected HTTP failures | `0.00%` (`0 / 102`) | `rate == 0` | Pass |
| Checks passed | `100.00%` (`102 / 102`) | — | Pass |
| Latency (`min` / `med` / `avg`) | `89.59 ms` / `395.58 ms` / `384.54 ms` | — | — |
| Latency (`p90` / `p95` / `max`) | `443.62 ms` / `449.42 ms` / `467.48 ms` | `p(95) < 500 ms` | Pass |
| Wall time / throughput | `0.8 s` (`0.5 s` scenario) / `129.12 req/s` | — | — |
| Exit code | `0` | `0` | Pass |

**Engineering note:** Under 50+ concurrent overlapping inserts on the same property, PostgreSQL's `EXCLUDE USING gist` constraint alone can trigger `40P01` XID deadlocks after `deadlock_timeout` (`1 s`). Acquiring a transaction-scoped per-property advisory lock (`pg_advisory_xact_lock(hashtextextended(property_id::text, 0))`) before inserting into `reservations` eliminated deadlocks while keeping the GiST exclusion constraint active as the database-level invariant.

Before introducing Redis-backed `TokenStateService`, every authenticated request queried `users` in PostgreSQL to verify `active` and `token_version`, pushing `peak_weekend_contention.js` to `p(95) = 911.63 ms` (`78.77 req/s`, exit code `99`). Caching `(active, token_version)` in Redis with a 60-second TTL and immediate post-commit eviction on password change brought `p(95)` back to `449.42 ms` (`exit 0`).

---

## 2. Mixed Multi-Property Booking and Deposit Flow (`k6/mixed_booking_flow.js`)

**Scenario:** Ramping up to 20 virtual users over 35 seconds (`5 -> 20` in 10 s, hold `20` for 20 s, ramp down to `0` in 5 s) across 10 bungalows. Each iteration creates a non-overlapping 2-night hold (`10,000.00 TL/night`, `30%` deposit = `6,000.00 TL`) and immediately settles the `IBAN` deposit through the two-transaction payment flow, followed by a teardown trial-balance check.

| Metric | Measured Result | Threshold | Status |
|---|---|---|---|
| Total HTTP requests | `13,462` | — | — |
| Completed hold + deposit cycles | `6,725` | — | — |
| Throughput | `379.77 req/s` (`189.71 bookings/s`) | — | — |
| HTTP failure rate | `0.00%` (`0 / 13,462`) | `rate < 0.01` | Pass |
| Checks passed | `100.00%` (`13,452 / 13,452`) | — | Pass |
| Latency (`min` / `med` / `avg`) | `7.90 ms` / `22.49 ms` / `42.35 ms` | — | — |
| Latency (`p90` / `p95` / `max`) | `74.67 ms` / `180.05 ms` / `852.43 ms` | `p(95) < 400 ms` | Pass |
| Exit code | `0` | `0` | Pass |

**Ledger check (teardown `GET /api/v1/ledger/trial-balance`):**
- `6,725` completed deposits × `6,000.00 TL` = **`40,350,000.00 TL`**
- `trial balance globally balanced` check passed (`200 OK`, `balanced = true`).

## Reproducing Locally

**Bash (Linux / macOS / Git Bash):**
```bash
VILLAGOV_RATE_LIMIT_ENABLED=false VILLAGOV_SEED_ENABLED=false docker compose up --build -d

docker run --rm --network villagov_default \
  -v "$(pwd)/k6:/scripts" -e BASE_URL=http://villagov-api:8080 \
  grafana/k6 run /scripts/peak_weekend_contention.js

docker run --rm --network villagov_default \
  -v "$(pwd)/k6:/scripts" -e BASE_URL=http://villagov-api:8080 \
  grafana/k6 run /scripts/mixed_booking_flow.js

docker compose down -v
```

**PowerShell (Windows):**
```powershell
$env:VILLAGOV_RATE_LIMIT_ENABLED = "false"
$env:VILLAGOV_SEED_ENABLED = "false"
docker compose up --build -d

docker run --rm --network villagov_default `
  -v "${PWD}/k6:/scripts" -e BASE_URL=http://villagov-api:8080 `
  grafana/k6 run /scripts/peak_weekend_contention.js

docker run --rm --network villagov_default `
  -v "${PWD}/k6:/scripts" -e BASE_URL=http://villagov-api:8080 `
  grafana/k6 run /scripts/mixed_booking_flow.js

docker compose down -v
```
