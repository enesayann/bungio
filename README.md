# Villagov

**Sapanca Villa & Bungalow Reservation, Double-Entry Deposit Ledger, and Bank Reconciliation Engine**

Villagov is a Java 21 / Spring Boot 3 backend built on PostgreSQL 16 and Redis 7. It targets the operational bottlenecks of seasonal villa and bungalow rentals in Sapanca, Turkey: preventing weekend double-bookings across concurrent channels (WhatsApp, Instagram, Web, Phone, Agencies), expiring unpaid deposit holds automatically, resolving bank gateway timeouts without double-charging, maintaining an append-only double-entry ledger, delivering webhook events via a transactional outbox, and reconciling end-of-day bank settlement files.

## Core Design

- **Multi-Tenant & Multi-Business Isolation (`OPERATOR` / `OWNER`):** Every domain table enforces `NOT NULL` `tenant_id` without a fallback default. Each operator account (`tenant`) can manage multiple **businesses** (`/api/v1/businesses`, each with its own WhatsApp phone, IBAN, and account holder); every villa/bungalow belongs to exactly one business via a composite foreign key `(business_id, tenant_id)`.
- **Operator Timeline & Vacancy Finder (`web/`):** Mobile-first (375 px) Turkish Next.js 16 App Router + TypeScript + Tailwind UI using an `HttpOnly` cookie BFF proxy (`src/proxy.ts` + `/api/proxy/[...path]`). JWT is never stored in `localStorage`. Supports horizontally scrollable timeline view with sticky villa column, monthly single-villa view, half-painted checkout days, quick vacancy finder by date range with business names, and one-tap gap-filling reservation moves with a 10-second undo bar.
- **Shareable Guest Links (No Guest Signup):** Unpredictable 192-bit `public_token` reservation links (`/api/v1/public/reservations/{publicToken}`) and public villa availability/hold endpoints (`/api/v1/public/properties/{slug}`) display the property's own business contact/IBAN details and dynamic cancellation policy while preserving GiST overlap protection.
- **Flexible Manual Payments & Total Adjustments:** Deposits are no longer auto-computed on hold creation. Operators can override the suggested total (`gecelik × gece`) on hold creation or later via `PATCH /api/v1/reservations/{id}/total` (never below paid amount), and record any number of partial payments (`IBAN`, `POS`, `CASH`) up to the remaining balance. First payment moves `HOLD → CONFIRMED`; settling the remaining balance moves to `PAID_IN_FULL`. Only one in-flight `PENDING`/`UNKNOWN` payment is permitted per reservation (including blocking concurrent cash entries). Operator holds expire after `180 min` (`VILLAGOV_OPERATOR_HOLD_TTL_MINUTES`); public holds expire after `15 min` (`VILLAGOV_PUBLIC_HOLD_TTL_MINUTES`).
- **Cancellation Preview & Refund Overrides:** `GET /api/v1/reservations/{id}/cancel-preview` suggests `0` retention at `>= 7` days before check-in, or `min(firstPayment, total × cancelDepositRatio) × 0.50` below `7` days. Operators can override the refund between `0` and `paidTry` with `expectedPaidTry` optimistic guarding (`409 PAID_AMOUNT_CHANGED`). Refunds are distributed LIFO across original payment channels.
- **Zero Double-Booking & Safe Reservation Move (`btree_gist` + Advisory Locks):** Reservations store half-open `[check_in, check_out)` `DATERANGE` intervals protected by a partial PostgreSQL exclusion constraint. Moving a reservation between villas in the same business (`POST /api/v1/reservations/{id}/move`) acquires both property advisory locks in sorted ID order, locks the reservation row `FOR UPDATE`, changes only `property_id` (preserving dates, total, payments, and `publicToken`), and evicts both Redis availability caches after commit.
- **Stripe-Style Idempotency Keys:** Backed by PostgreSQL `UNIQUE (scope, idempotency_key)` and SHA-256 request hashing. Concurrent in-flight duplicates fail fast with `409 IDEMPOTENCY_IN_PROGRESS` (`Retry-After: 1`); reusing a key with a different payload returns `409`.
- **Two-Transaction Payment Flow (Simulated In-Memory Bank Gateway):** External bank calls run against a deterministic simulated in-memory `MockBankGateway` outside any open database transaction (no real card/POS integration). Timeouts transition the intent to `UNKNOWN` (`202 Accepted`), and `PaymentAndRefundWorker` polls both `UNKNOWN` intents and stale `PENDING` intents (crash recovery after `60 s` by default) to settle or fail them safely. `EXPIRED` is terminal: if a late bank debit arrives after expiry, Villagov posts it to the ledger and queues an automatic refund so bank reconciliation stays exact.
- **Append-Only Double-Entry Ledger:** Monetary amounts use `NUMERIC(12,2)` and Java `BigDecimal`. PostgreSQL triggers block `UPDATE`/`DELETE` on ledger tables and enforce `SUM(debit_try) = SUM(credit_try)` on every commit (`DEFERRABLE INITIALLY DEFERRED`). Every succeeded payment posts `PAYMENT_RECEIPT` (`BANK_CLEARING` / `CASH_ON_HAND` → `DEPOSIT_LIABILITY`). Reaching zero remaining balance posts `REVENUE_RECOGNITION` (`DEPOSIT_LIABILITY` → `BOOKING_REVENUE`) and accrues `AGENCY` commission (`AGENCY_COMMISSION` / `AGENCY_PAYABLE`) in the same transaction.
- **Transactional Outbox (At-Least-Once Delivery + Idempotent Processing):** Workers claim due events via `FOR UPDATE SKIP LOCKED` with a 30-second lease, sign outbound payloads with HMAC-SHA256, retry failures with exponential backoff + jitter, and move exhausted events to `DEAD_LETTER`.
- **End-of-Day Bank Reconciliation:** Matches CSV or JSON bank statements against `SUCCEEDED` bank-channel (`IBAN`/`POS`) intents settled within the `Europe/Istanbul` day window, detecting `MISSING_IN_LEDGER`, `MISSING_IN_BANK`, `AMOUNT_MISMATCH`, `DIRECTION_MISMATCH`, and `DUPLICATE_BANK_TX` while rejecting duplicate statement uploads by SHA-256.
- **Redis Supporting Layer:** Tiered fixed-window rate limiting (`/auth` 20 rpm, `/public` 30 rpm, operator APIs 120 rpm, plus an hourly public-hold IP cap via `VILLAGOV_RATE_LIMIT_PUBLIC_HOLDS_PER_HOUR`, default `5`; fails open if Redis is unavailable). Never trusts client-supplied `X-Client-Id`; when the immediate socket peer is listed in `VILLAGOV_TRUSTED_PROXIES`, walks `X-Forwarded-For` right-to-left and selects the first untrusted address. `TokenStateService` caches `(active, token_version)` for `60 s` with immediate post-commit eviction on password change, falling back to PostgreSQL on cache miss or Redis outage. Short-TTL availability caching captures the per-property Redis version counter (`INCR`) before querying PostgreSQL so concurrent writes cannot be overwritten with stale reads.
- **Public Hold Abuse Guardrails:** Anonymous guest holds (`/api/v1/public/properties/{slug}/holds`) enforce a maximum advance horizon (`365` days), maximum stay length (`14` nights), an hourly per-IP cap (`VILLAGOV_RATE_LIMIT_PUBLIC_HOLDS_PER_HOUR`, default `5`), and active unpaid hold limits per normalized phone number (`1` per villa, `2` per tenant). Phone limits run after idempotency replay and inside a transaction-scoped `(tenant_id, phone)` advisory lock so mobile retries return the original `201` reservation and concurrent bursts cannot bypass the cap.

## Verified Benchmarks

| Check | Scope | Measured Result | Report |
|---|---|---|---|
| Peak weekend contention (`k6`, post-JWT) | 100 concurrent VUs on 1 villa & weekend | `1` created (`201`), `99` conflicts (`409`), `0%` errors, `p95 = 449.42 ms` (`129.12 req/s`) | [k6-report.md](docs/benchmarks/k6-report.md) |
| Mixed hold + deposit load (`k6`, post-JWT) | 20 VUs over 35 s across 10 villas (`13,462` reqs) | `379.77 req/s`, `p95 = 180.05 ms`, `0%` errors, `6,725` cycles (`40,350,000.00 TL`), `balanced = true` | [k6-report.md](docs/benchmarks/k6-report.md) |
| End-of-day reconciliation | 10,000 ledger rows vs. 10,001 bank rows | `9,997` matched, `5 / 5` injected mismatches detected in `49–53 ms` | [explain-analyze.md](docs/benchmarks/explain-analyze.md) |
| Outbox partial index | 5,020 rows (`5,000 SENT`, `20 PENDING`) | `Index Scan` on `idx_outbox_pending_due`, `2` buffers, `0.033 ms` | [explain-analyze.md](docs/benchmarks/explain-analyze.md) |
| Reservation GiST index | 10,200 active rows across 51 properties | `Bitmap Index Scan` on `idx_reservations_property_active_period`, `3` buffers, `0.098 ms` | [explain-analyze.md](docs/benchmarks/explain-analyze.md) |

## Quick Start (Docker Compose)

```bash
docker compose up --build
```

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- Health Check: `http://localhost:8080/actuator/health`

### Running the Operator Web UI (`web/`)

```bash
cd web
cp .env.example .env.local
npm install
npm run dev
```

Open `http://localhost:3000` and sign in with the seeded demo operator account (`operator@sapancagol.com` / `Villagov2026!`). When running a production build (`npm run build && npm run start`) over plain local HTTP, set `VILLAGOV_COOKIE_SECURE=false` in `web/.env.local`.

## Running Tests and Load Benchmarks

### Integration and Concurrency Suite (Testcontainers: PostgreSQL 16 + Redis 7)
```bash
./mvnw -B verify
```

### k6 Load Tests (via Docker)
Start the API with `VILLAGOV_RATE_LIMIT_ENABLED=false` and `VILLAGOV_SEED_ENABLED=false` for synthetic load benchmarks (both Compose files now forward these variables alongside `VILLAGOV_TRUSTED_PROXIES` and `VILLAGOV_RATE_LIMIT_PUBLIC_HOLDS_PER_HOUR`).

**Bash:**
```bash
VILLAGOV_RATE_LIMIT_ENABLED=false VILLAGOV_SEED_ENABLED=false docker compose up --build -d

docker run --rm --network villagov_default \
  -v "$(pwd)/k6:/scripts" -e BASE_URL=http://villagov-api:8080 \
  grafana/k6 run /scripts/peak_weekend_contention.js

docker run --rm --network villagov_default \
  -v "$(pwd)/k6:/scripts" -e BASE_URL=http://villagov-api:8080 \
  grafana/k6 run /scripts/mixed_booking_flow.js
```

**PowerShell:**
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
```

## API Overview (`/api/v1`)

CORS is pre-configured for local web/mobile frontend development (`http://localhost:3000`, `http://localhost:5173`, override via `VILLAGOV_CORS_ALLOWED_ORIGINS`). Local `docker compose up --build` seeds demo accounts (`operator@sapancagol.com`, `evsahibi@sapancagol.com`, `operator@kirkpinar.com` — password `Villagov2026!`).

| Method | Endpoint | Access | Description |
|---|---|---|---|
| `POST` | `/auth/register` | Public | Register a new villa/bungalow operator business and issue JWT |
| `POST` | `/auth/login` | Public | Authenticate `OPERATOR` or `OWNER` and issue JWT |
| `GET` | `/auth/me` | `OPERATOR` / `OWNER` | Fetch current user and tenant profile |
| `POST` | `/auth/change-password` | `OPERATOR` / `OWNER` | Change current user password |
| `GET` / `PATCH` | `/tenant` | `OPERATOR` | View or update tenant profile (syncs single business automatically) |
| `GET` / `POST` / `PATCH` | `/businesses` | `OPERATOR` | List, create, or update businesses (name, WhatsApp, IBAN, account holder) |
| `GET` | `/calendar?from=&to=&businessId=` | `OPERATOR` | Active properties and overlapping stays (max 62 days, no row limit) |
| `GET` / `POST` | `/owners` | `OPERATOR` | List property owners or create/assign an `OWNER` to tenant villas |
| `DELETE` | `/owners/{ownerId}/properties/{propertyId}` | `OPERATOR` | Revoke an owner's access to a villa |
| `GET` | `/dashboard/today` | `OPERATOR` | Today's check-ins, check-outs, active holds, unknown payments, and monthly collections |
| `GET` | `/properties?activeOnly=&businessId=` | `OPERATOR` | List tenant villa and bungalow properties |
| `GET` | `/properties/available?checkIn=&checkOut=&businessId=` | `OPERATOR` | Find vacant active villas with business name and suggested total |
| `POST` | `/properties` | `OPERATOR` | Create a villa or bungalow property (`businessId` required if >1 business) |
| `GET` / `PATCH` | `/properties/{id}` | `OPERATOR` | Retrieve or update property details, business, rate, deposit ratio, or active state |
| `GET` | `/properties/{id}/availability?from=&to=` | `OPERATOR` | Query availability calendar (Redis cached with O(1) version invalidation) |
| `GET` | `/reservations?propertyId=&status=&from=&to=&q=` | `OPERATOR` | Filter and search tenant reservations (`totalAmountTry`, `paidAmountTry`, `remainingAmountTry`) |
| `POST` | `/reservations/holds` | `OPERATOR` | Create a timed `HOLD` (`180 min` default, optional `totalAmountTry`, `Idempotency-Key` required) |
| `GET` | `/reservations/{id}` | `OPERATOR` | Retrieve reservation and payment intent history |
| `PATCH` | `/reservations/{id}/notes` | `OPERATOR` | Update operational guest/housekeeping notes |
| `PATCH` | `/reservations/{id}/total` | `OPERATOR` | Update reservation total (`>= paid`; settles to `PAID_IN_FULL` if equal to paid) |
| `POST` | `/reservations/{id}/release-hold` | `OPERATOR` | Manually expire an unpaid `HOLD` when no payment is in flight |
| `GET` | `/reservations/{id}/move-options` | `OPERATOR` | Same-business vacant move targets with `lowerCapacity` and `differentOwner` flags |
| `POST` | `/reservations/{id}/move` | `OPERATOR` | Move reservation between villas in the same business (`Idempotency-Key` required) |
| `POST` | `/reservations/{id}/payments` | `OPERATOR` | Record flexible `PAYMENT` (`method` + `amountTry`, `Idempotency-Key` required) |
| `GET` | `/reservations/{id}/cancel-preview` | `OPERATOR` | Preview days left, paid total, suggested retention, and suggested refund |
| `POST` | `/reservations/{id}/cancel` | `OPERATOR` | Cancel before check-in (optional `refundAmountTry` + `expectedPaidTry`, LIFO channel-split refunds) |
| `GET` / `POST` | `/reconciliation/runs` | `OPERATOR` | List runs or execute end-of-day reconciliation (`application/json` or `text/csv`) |
| `GET` | `/reconciliation/runs/{runId}` | `OPERATOR` | Fetch reconciliation summary and mismatch details |
| `GET` | `/ledger/trial-balance` | `OPERATOR` | Inspect per-account totals and verify tenant balance |
| `GET` | `/ledger/entries?limit=` | `OPERATOR` | Inspect recent double-entry journal postings and lines |
| `GET` | `/owner/overview?month=YYYY-MM&propertyId=` | `OWNER` | Read-only monthly occupancy, day-prorated gross/net revenue, and phone-masked bookings |
| `GET` | `/public/properties/{slug}?from=&to=` | Public | Shareable villa summary and live availability calendar |
| `POST` | `/public/properties/{slug}/holds` | Public | Create a 15-minute guest `HOLD` (`Idempotency-Key` required) |
| `GET` | `/public/reservations/{publicToken}` | Public | Shareable guest reservation status, countdown, IBAN, and cancellation policy |

## Production Compose and Automated Backups

- Copy `.env.example` to `.env` with strong secrets (`POSTGRES_PASSWORD`, `VILLAGOV_JWT_SECRET`, `VILLAGOV_OUTBOX_HMAC_SECRET`, `VILLAGOV_CORS_ALLOWED_ORIGINS`), then start with:
  ```bash
  docker compose -f docker-compose.prod.yml up --build -d
  ```
- Daily verified PostgreSQL snapshot (`pg_dump -Fc` + `pg_restore --list` TOC verification + 14-day retention pruning):
  - Linux / Server cron: `./ops/backup-postgres.sh` (restore with `./ops/restore-postgres.sh backups/<file>.dump`)
  - Windows PowerShell: `.\ops\backup-postgres.ps1`

## Docs

- Design Specification: `docs/design/2026-12-30-villagov-design.md`
- Implementation Plan: `docs/plans/2026-12-30-villagov-implementation-plan.md`
- PostgreSQL Query Plans: `docs/benchmarks/explain-analyze.md`
- k6 Load Report: `docs/benchmarks/k6-report.md`
