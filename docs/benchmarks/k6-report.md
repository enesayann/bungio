# k6 Load and Contention Benchmark Report

Measured locally against the full Docker Compose stack (`villagov-api` on Java 21 / Spring Boot 3.4.5, `postgres:16-alpine`, `redis:7-alpine`) with `grafana/k6` running on the shared `villagov_default` bridge network (`BASE_URL=http://villagov-api:8080`).

## 1. Peak Weekend Contention (`k6/peak_weekend_contention.js`)

**Scenario:** 100 virtual users send `POST /api/v1/reservations/holds` simultaneously for the same Sapanca bungalow and the same 2-night weekend (`2027-07-10` to `2027-07-12`), each with a unique `Idempotency-Key`.

| Metric | Measured Result | Threshold | Status |
|---|---|---|---|
| Holds created (`201 Created`) | `1` | `count == 1` | Pass |
| Overlap conflicts (`409 DATE_RANGE_UNAVAILABLE`) | `99` | `count == 99` | Pass |
| Unexpected HTTP failures | `0.00%` (`0 / 101`) | `rate == 0` | Pass |
| Checks passed | `100.00%` (`101 / 101`) | — | Pass |
| Latency (`min` / `med` / `avg`) | `121.81 ms` / `273.53 ms` / `268.50 ms` | — | — |
| Latency (`p90` / `p95` / `max`) | `311.99 ms` / `319.09 ms` / `323.48 ms` | `p(95) < 500 ms` | Pass |
| Wall time / throughput | `0.5 s` / `212.90 req/s` | — | — |

**Engineering note:** Under 50+ concurrent overlapping inserts on the same property, PostgreSQL's `EXCLUDE USING gist` constraint alone can trigger `40P01` XID deadlocks after `deadlock_timeout` (`1 s`). Acquiring a transaction-scoped per-property advisory lock (`pg_advisory_xact_lock(hashtextextended(property_id::text, 0))`) before inserting into `reservations` eliminated deadlocks completely while keeping the GiST exclusion constraint active as the database-level invariant and leaving other properties uncontended.

---

## 2. Mixed Multi-Property Booking and Deposit Flow (`k6/mixed_booking_flow.js`)

**Scenario:** Ramping up to 20 virtual users over 35 seconds (`5 -> 20` in 10 s, hold `20` for 20 s, ramp down to `0` in 5 s) across 10 bungalows. Each iteration creates a non-overlapping 2-night hold (`10,000.00 TL/night`, `30%` deposit = `6,000.00 TL`) and immediately settles the `IBAN` deposit through the two-transaction payment flow, followed by a teardown trial-balance check.

| Metric | Measured Result | Threshold | Status |
|---|---|---|---|
| Total HTTP requests | `34,661` | — | — |
| Completed hold + deposit cycles | `17,325` | — | — |
| Throughput | `981.21 req/s` (`490.45 bookings/s`) | — | — |
| HTTP failure rate | `0.00%` (`0 / 34,661`) | `rate < 0.01` | Pass |
| Checks passed | `100.00%` (`34,651 / 34,651`) | — | Pass |
| Latency (`min` / `med` / `avg`) | `4.50 ms` / `14.93 ms` / `16.39 ms` | — | — |
| Latency (`p90` / `p95` / `max`) | `20.74 ms` / `25.23 ms` / `690.36 ms` | `p(95) < 400 ms` | Pass |

**Ledger verification (`GET /api/v1/ledger/trial-balance`):**
- `17,325` deposits × `6,000.00 TL` = **`103,950,000.00 TL`**
- `BANK_CLEARING` total debits: **`103,950,000.00 TL`**
- `DEPOSIT_LIABILITY` total credits: **`103,950,000.00 TL`**
- Global balance check: **`balanced = true`** (`0.00 TL` discrepancy)

## Reproducing Locally

```bash
docker compose up --build -d

docker run --rm --network villagov_default \
  -v "$(pwd)/k6:/scripts" -e BASE_URL=http://villagov-api:8080 \
  grafana/k6 run /scripts/peak_weekend_contention.js

docker run --rm --network villagov_default \
  -v "$(pwd)/k6:/scripts" -e BASE_URL=http://villagov-api:8080 \
  grafana/k6 run /scripts/mixed_booking_flow.js

curl -s http://localhost:8080/api/v1/ledger/trial-balance
docker compose down -v
```
