# Bungio

<p><img src="web/public/logo-horizontal.svg" alt="Bungio" height="44" /></p>

Bungio is a reservation, deposit ledger, and bank reconciliation app for seasonal villa and bungalow rentals in Sapanca, Turkey. The backend runs on Java 21, Spring Boot 3, PostgreSQL 16, and Redis 7. The frontend in `web/` is a mobile-first Turkish Next.js 16 App Router app.

It handles the day-to-day problems that come up when bookings arrive from WhatsApp, Instagram, phone, web, and agencies at the same time: stopping double-bookings, expiring unpaid holds, recovering from bank timeouts without charging twice, keeping an immutable double-entry ledger, sending webhooks through an outbox, and reconciling daily bank statements.

## What is inside

### Backend (`src/`)

Every domain table requires a non-null `tenant_id`. One operator account can run multiple businesses under `/api/v1/businesses`, each with its own WhatsApp number, IBAN, and account holder. Every villa or bungalow belongs to one business through a composite foreign key `(business_id, tenant_id)`.

Double-bookings are blocked in PostgreSQL, not just in application code. Reservations store half-open `[check_in, check_out)` `DATERANGE` values with a partial `btree_gist` exclusion constraint. Moving a reservation between villas in the same business (`POST /api/v1/reservations/{id}/move`) takes advisory locks on both properties in sorted ID order, locks the row `FOR UPDATE`, changes only `property_id`, and clears both Redis availability cache entries after commit.

Payments are manual and flexible by default (`VILLAGOV_BANK_GATEWAY_ENABLED=false`). Operators can override the suggested total (`nightly rate x nights`, using Friday/Saturday weekend rates and custom date-range overrides when configured) when creating a hold, later with `PATCH /api/v1/reservations/{id}/total`, or when rescheduling (`POST /api/v1/reservations/{id}/reschedule`, which also allows raising the total on a `PAID_IN_FULL` booking and reopening it to `CONFIRMED` with a balanced `REVENUE_REVERSAL`). Operators record partial payments by `IBAN`, `POS`, or `CASH` with an optional `bankReference`, and can correct mistaken entries through append-only reversals (`POST /api/v1/reservations/{id}/payments/{paymentId}/reverse`). The first payment changes `HOLD` to `CONFIRMED`, and paying the remaining balance sets `PAID_IN_FULL`. Only one `PENDING` or `UNKNOWN` payment can be in flight per reservation, which also blocks concurrent cash entries. Operator holds expire after `180 min` (`VILLAGOV_OPERATOR_HOLD_TTL_MINUTES`), and public guest holds expire after `15 min` (`VILLAGOV_PUBLIC_HOLD_TTL_MINUTES`).

Canceling before check-in goes through `GET /api/v1/reservations/{id}/cancel-preview`. At 7 days or more before check-in the suggested retention is `0`. Under 7 days, it suggests `min(firstPayment, total x cancelDepositRatio) x 0.50`. Operators can override the refund between `0` and `paidTry`, guarded by `expectedPaidTry` (`409 PAID_AMOUNT_CHANGED`). Refunds go back LIFO across the original payment methods.

All state-changing endpoints that need replay safety use PostgreSQL idempotency keys (`UNIQUE (scope, idempotency_key)`) with SHA-256 request hashing. Concurrent duplicates get `409 IDEMPOTENCY_IN_PROGRESS` (`Retry-After: 1`), and reusing a key with a different body returns `409`.

Bank calls run outside open database transactions against a simulated in-memory `MockBankGateway`. There is no real card or POS integration. Timeouts move the payment intent to `UNKNOWN` (`202 Accepted`), and `PaymentAndRefundWorker` polls both `UNKNOWN` and stale `PENDING` intents (60 seconds by default) to settle or fail them. If a late bank debit lands after a hold has already expired, Bungio records it in the ledger and queues an automatic refund.

The ledger uses `NUMERIC(12,2)` in PostgreSQL and `BigDecimal` in Java. Triggers block `UPDATE` and `DELETE` on ledger tables and check `SUM(debit_try) = SUM(credit_try)` on commit (`DEFERRABLE INITIALLY DEFERRED`). Settled payments post `PAYMENT_RECEIPT` (`BANK_CLEARING` or `CASH_ON_HAND` to `DEPOSIT_LIABILITY`). Reaching zero balance posts `REVENUE_RECOGNITION` (`DEPOSIT_LIABILITY` to `BOOKING_REVENUE`) and accrues `AGENCY` commission when applicable.

Outbound webhooks go through a transactional outbox. Workers claim due rows with `FOR UPDATE SKIP LOCKED` and a 30-second lease, sign payloads with HMAC-SHA256, retry with exponential backoff and jitter, and send exhausted rows to `DEAD_LETTER`. Delivery is at-least-once with idempotent processing.

End-of-day reconciliation matches CSV or JSON bank statements against `SUCCEEDED` bank-channel (`IBAN`/`POS`) intents in the `Europe/Istanbul` day window, excluding `REVERSAL` rows and reversed payments. Entries with a `provider_tx_id` / `bankReference` (unique per tenant, max 64 chars) match strictly by reference ID and increment `matchedCount`; manual entries saved without a reference are matched by exact same-day direction and amount, reported separately in `fallbackMatchedCount` and `fallbackMatches` with `ambiguous: true` whenever multiple unreferenced transactions share the same amount and direction. It flags `MISSING_IN_LEDGER`, `MISSING_IN_BANK`, `AMOUNT_MISMATCH`, `DIRECTION_MISMATCH`, and `DUPLICATE_BANK_TX`, and rejects duplicate statement uploads by SHA-256.

Additional operator capabilities in `src/`:
- **Maintenance blocks & rescheduling:** `property_blocks` stores non-overlapping manual blocks and imported iCal blocks using GiST exclusion constraints. Rescheduling (`POST /api/v1/reservations/{id}/reschedule`) keeps existing payments intact and posts `REVENUE_REVERSAL` when a `PAID_IN_FULL` stay is extended to a higher total.
- **Dynamic pricing:** `PricingService` resolves nightly quotes with priority: custom date-range override (`property_price_overrides`), then Friday/Saturday `weekend_rate_try`, then base `nightly_rate_try`.
- **Two-way iCal (`.ics`) sync:** Public export (`/api/v1/public/properties/{icalToken}/calendar.ics`) strips guest names, phones, and amounts. Import fetches external feeds without redirects, enforces SSRF blocking (private, loopback, link-local, CGNAT, and IPv6 unique-local addresses), caps streamed reads at 2 MB, requires a valid `BEGIN:VCALENDAR` / `END:VCALENDAR` envelope before replacing blocks, ignores self-exported `@villagov.local` UIDs to avoid echo conflicts, persists `skipped_conflicts`, and emits `ICAL_SYNC_CONFLICT_DETECTED` to the outbox when external dates overlap existing bookings.
- **Housekeeping & monthly kasa:** Properties track `READY` / `NEEDS_CLEANING` / `IN_PROGRESS` status. `/api/v1/finance/*` aggregates monthly collections, expenses, occupancy, and serves UTF-8 BOM CSV exports with formula-injection neutralization.
- **Auth & refresh rotation:** Supports email/phone login, optional Google ID token verification via pure-JDK RS256/JWKS (`VILLAGOV_GOOGLE_CLIENT_ID`), and 30-day rotating `HttpOnly` refresh tokens with replay detection.

*Scope note:* Owner Portal (`/api/v1/owner/overview`) and Reconciliation (`/api/v1/reconciliation/*`) are currently backend APIs only; the web UI covers daily operator calendar, booking, iCal/pricing management, and monthly finance workflows.

Redis handles supporting state and fails open if unavailable:
- Fixed-window rate limits: `/auth` 20 rpm, `/public` 30 rpm, operator APIs 120 rpm, plus an hourly public-hold IP cap (`VILLAGOV_RATE_LIMIT_PUBLIC_HOLDS_PER_HOUR`, default `5`). Client-supplied `X-Client-Id` is ignored. When the socket peer is listed in `VILLAGOV_TRUSTED_PROXIES`, `X-Forwarded-For` is walked right-to-left to pick the first untrusted IP.
- `TokenStateService` caches `(active, token_version)` for 60 seconds and evicts right after commit when a password changes.
- Availability caching records the property's Redis version counter (`INCR`) before querying PostgreSQL so concurrent writes do not get overwritten by older reads.

Anonymous guest holds (`/api/v1/public/properties/{slug}/holds`) limit bookings to 365 days ahead and 14 nights, enforce the hourly per-IP limit, and cap active unpaid holds per normalized phone number (1 per villa, 2 per tenant). Phone checks run after idempotency replay inside a `(tenant_id, phone)` advisory lock so mobile retries return the original `201` and bursts cannot slip past the cap.

### Frontend (`web/`)

The web app uses Next.js 16 App Router, TypeScript, Tailwind CSS, `@base-ui/react` (`Drawer`, no `vaul`), `lucide-react`, `date-fns` (`tr` locale), and `react-day-picker`. It is Turkish-only and light mode only (`#FAFAF9` background, `#FFFFFF` cards, `#14532D` pine green actions), with `Plus Jakarta Sans` and `IBM Plex Mono` plus a PWA manifest at `/manifest.webmanifest`.

Auth tokens stay inside an `HttpOnly` cookie (`villagov_session`) managed by the Next.js BFF routes under `src/app/api/auth/*`, `src/app/api/proxy/[...path]`, and `src/proxy.ts`. JWT is never written to `localStorage`.

- `/login`: single column on mobile, 50/50 split on desktop. Supports email or Turkish phone number login (`+90 555 111 22 33` or `0555...`), password visibility toggle, explicit `401` / `429` / `403` errors, and a first-time setup tab that registers a new operator via `/api/auth/register`.
- `/calendar`: today's summary strip (clickable pending holds, check-ins/check-outs, cleaning badge), desktop 14-day CSS Grid tape chart with sticky villa names and diagonal turnover bars (no drag-and-drop), plus vertical-first mobile `Günlük` (with housekeeping toggle) and `Aylık` views. `Boş Bak` finds available villas across multi-night ranges and passes dynamic price quotes straight into the booking drawer.
- Quick-hold / block drawer: switches between `Misafir` (quick hold with `1`/`2`/`3` nights or `react-day-picker`, dynamic `/quote` pricing, `+90 5` phone formatting, `409` alternatives, and embedded `wa.me/90...` confirmation) and `Tarihi Kapat` (manual maintenance/personal blocks).
- Deposit / detail drawer: `Toplam | Alınan | Kalan` summary, `IBAN` / `POS` / `Nakit` payment entry with optional bank reference field, `Tarih Değiştir` reschedule picker (auto-quotes new dates and allows raising `PAID_IN_FULL` totals), `+2 Saat Uzat`, inline villa move with 10-second undo, 2-step `Düzelt` payment reversal, and `EXPIRED` / `UNKNOWN` states.
- `/finance`: monthly tahsilat/gider/net kasa summary, per-villa breakdown, expense CRUD, and formula-safe Excel CSV download.
- `/reservations`: searchable list with status filters including `CANCELLED` and `EXPIRED`.
- `/r/[token]`: public guest summary page (SSR, no login required) with a live countdown tied to backend `holdExpiresAt`, `IBM Plex Mono` copy buttons for IBAN and reservation code (hidden once `EXPIRED` or `CANCELLED`), concrete 2-line 7-day cancellation dates, and a fixed bottom WhatsApp button.

## Benchmarks

| Check | Scope | Measured result | Report |
| --- | --- | --- | --- |
| Peak weekend contention (`k6`, post-JWT) | 100 concurrent VUs on 1 villa and weekend | `1` created (`201`), `99` conflicts (`409`), `0%` errors, `p95 = 449.42 ms` (`129.12 req/s`) | [k6-report.md](docs/benchmarks/k6-report.md) |
| Mixed hold + deposit load (`k6`, post-JWT) | 20 VUs over 35 s across 10 villas (`13,462` reqs) | `379.77 req/s`, `p95 = 180.05 ms`, `0%` errors, `6,725` cycles (`40,350,000.00 TL`), `balanced = true` | [k6-report.md](docs/benchmarks/k6-report.md) |
| End-of-day reconciliation | 10,000 ledger rows vs. 10,001 bank rows | `9,997` matched, `5 / 5` injected mismatches detected in `49–53 ms` | [explain-analyze.md](docs/benchmarks/explain-analyze.md) |
| Outbox partial index | 5,020 rows (`5,000 SENT`, `20 PENDING`) | `Index Scan` on `idx_outbox_pending_due`, `2` buffers, `0.033 ms` | [explain-analyze.md](docs/benchmarks/explain-analyze.md) |
| Reservation GiST index | 10,200 active rows across 51 properties | `Bitmap Index Scan` on `idx_reservations_property_active_period`, `3` buffers, `0.098 ms` | [explain-analyze.md](docs/benchmarks/explain-analyze.md) |

## Quick start

Start the backend with Docker Compose:

```bash
docker compose up --build
```

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- Health check: `http://localhost:8080/actuator/health`

Start the web UI:

```bash
cd web
cp .env.example .env.local
npm install
npm run dev
```

Open `http://localhost:3000` and sign in with the seeded demo operator account (`operator@sapancagol.com` or `+90 555 111 22 33`, password `Villagov2026!`). If you run `npm run build && npm run start` over plain local HTTP, set `VILLAGOV_COOKIE_SECURE=false` in `web/.env.local`.

## Tests and load scripts

Run the integration and concurrency suite (uses Testcontainers with PostgreSQL 16 and Redis 7):

```bash
./mvnw -B verify
```

To run the `k6` load tests against Docker, disable rate limiting and seeding first:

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

## API overview (`/api/v1`)

CORS allows `http://localhost:3000` and `http://localhost:5173` by default (`VILLAGOV_CORS_ALLOWED_ORIGINS` overrides it). Demo accounts seeded by local Docker Compose are `operator@sapancagol.com`, `evsahibi@sapancagol.com`, and `operator@kirkpinar.com`, all with password `Villagov2026!`.

| Method | Endpoint | Access | Description |
| --- | --- | --- | --- |
| `POST` | `/auth/register` | Public | Register an operator business and issue JWT |
| `POST` | `/auth/login` | Public | Sign in with email (or operator phone number) and password |
| `GET` | `/auth/me` | `OPERATOR` / `OWNER` | Fetch current user and tenant profile |
| `POST` | `/auth/change-password` | `OPERATOR` / `OWNER` | Change current user password |
| `GET` / `PATCH` | `/tenant` | `OPERATOR` | View or update tenant profile (syncs single business automatically) |
| `GET` / `POST` / `PATCH` | `/businesses` | `OPERATOR` | List, create, or update businesses (name, WhatsApp, IBAN, account holder) |
| `GET` | `/calendar?from=&to=&businessId=` | `OPERATOR` | Active properties and overlapping stays (max 62 days, no row limit) |
| `GET` / `POST` | `/owners` | `OPERATOR` | List property owners or assign an `OWNER` to villas |
| `DELETE` | `/owners/{ownerId}/properties/{propertyId}` | `OPERATOR` | Revoke an owner's access to a villa |
| `GET` | `/dashboard/today` | `OPERATOR` | Today's check-ins, check-outs, active holds, unknown payments, and monthly collections |
| `GET` | `/properties?activeOnly=&businessId=` | `OPERATOR` | List tenant villa and bungalow properties |
| `GET` | `/properties/available?checkIn=&checkOut=&businessId=` | `OPERATOR` | Find vacant active villas with business name and suggested total |
| `POST` | `/properties` | `OPERATOR` | Create a villa or bungalow (`businessId` required if >1 business) |
| `GET` / `PATCH` | `/properties/{id}` | `OPERATOR` | Fetch or update property details, rate, deposit ratio, or active state |
| `GET` | `/properties/{id}/availability?from=&to=` | `OPERATOR` | Availability calendar (Redis cached with version invalidation) |
| `GET` | `/reservations?propertyId=&status=&from=&to=&q=` | `OPERATOR` | Filter and search reservations |
| `POST` | `/reservations/holds` | `OPERATOR` | Create a timed `HOLD` (`180 min` default, `Idempotency-Key` required) |
| `GET` | `/reservations/{id}` | `OPERATOR` | Fetch reservation and payment intent history |
| `PATCH` | `/reservations/{id}/notes` | `OPERATOR` | Update operational notes |
| `PATCH` | `/reservations/{id}/total` | `OPERATOR` | Update reservation total (`>= paid`; settles to `PAID_IN_FULL` when equal) |
| `POST` | `/reservations/{id}/release-hold` | `OPERATOR` | Manually expire an unpaid `HOLD` with no payment in flight |
| `POST` | `/reservations/{id}/extend-hold` | `OPERATOR` | Extend an active `HOLD` expiry (15–720 min, max +24h from now) |
| `GET` | `/reservations/{id}/move-options` | `OPERATOR` | Same-business vacant move targets with capacity and owner flags |
| `POST` | `/reservations/{id}/move` | `OPERATOR` | Move reservation between villas in the same business (`Idempotency-Key` required) |
| `POST` | `/reservations/{id}/reschedule` | `OPERATOR` | Reschedule dates and optionally update total (`PAID_IN_FULL` reopens if raised) |
| `POST` | `/reservations/{id}/payments` | `OPERATOR` | Record flexible `PAYMENT` (`method`, `amountTry`, optional `bankReference`, `Idempotency-Key` required) |
| `POST` | `/reservations/{id}/payments/{paymentId}/reverse` | `OPERATOR` | Append-only balanced `REVERSAL` for a succeeded incoming payment |
| `GET` / `POST` / `DELETE` | `/blocks` (`/{id}`) | `OPERATOR` | List, create, or remove maintenance/personal property date blocks |
| `PATCH` | `/properties/{id}/housekeeping` | `OPERATOR` | Update cleaning status (`READY`, `NEEDS_CLEANING`, `IN_PROGRESS`) |
| `GET` | `/properties/{id}/quote?checkIn=&checkOut=` | `OPERATOR` | Compute dynamic stay price (override > weekend > base rate) |
| `GET` / `POST` / `DELETE` | `/properties/{id}/price-overrides` (`/{overrideId}`) | `OPERATOR` | Manage holiday and seasonal nightly price overrides |
| `GET` / `POST` / `DELETE` | `/properties/{id}/ical-feeds` (`/{feedId}`) | `OPERATOR` | Manage external `.ics` calendar feeds (SSRF guarded) |
| `POST` | `/properties/{id}/ical-feeds/{feedId}/sync` | `OPERATOR` | Pull and validate external `.ics` feed (2 MB streaming cap, conflict tracking) |
| `GET` | `/finance/summary?month=&businessId=` | `OPERATOR` | Monthly collections, expenses, net cashflow, occupancy, and villa breakdown |
| `POST` / `DELETE` | `/finance/expenses` (`/{id}`) | `OPERATOR` | Record or remove operating expenses |
| `GET` | `/finance/export.csv?month=&businessId=` | `OPERATOR` | Download formula-safe UTF-8 BOM CSV report |
| `GET` | `/public/properties/{icalToken}/calendar.ics` | Public | Privacy-safe `.ics` export (no guest names, phones, or prices) |
| `GET` | `/reservations/{id}/cancel-preview` | `OPERATOR` | Preview days left, paid total, suggested retention, and suggested refund |
| `POST` | `/reservations/{id}/cancel` | `OPERATOR` | Cancel before check-in (optional `refundAmountTry` and `expectedPaidTry`, LIFO refunds) |
| `GET` / `POST` | `/reconciliation/runs` | `OPERATOR` | List runs or execute reconciliation (`application/json` or `text/csv`) |
| `GET` | `/reconciliation/runs/{runId}` | `OPERATOR` | Fetch reconciliation summary and mismatch details |
| `GET` | `/ledger/trial-balance` | `OPERATOR` | Inspect per-account totals and verify tenant balance |
| `GET` | `/ledger/entries?limit=` | `OPERATOR` | Inspect recent double-entry journal postings |
| `GET` | `/owner/overview?month=YYYY-MM&propertyId=` | `OWNER` | Read-only monthly occupancy, prorated revenue, and phone-masked bookings |
| `GET` | `/public/properties/{slug}?from=&to=` | Public | Shareable villa summary and availability calendar |
| `POST` | `/public/properties/{slug}/holds` | Public | Create a 15-minute guest `HOLD` (`Idempotency-Key` required) |
| `GET` | `/public/reservations/{publicToken}` | Public | Shareable guest reservation status, countdown, IBAN, and cancellation policy |

## Production compose and backups

Copy `.env.example` to `.env`, set strong values for `POSTGRES_PASSWORD`, `VILLAGOV_JWT_SECRET`, `VILLAGOV_OUTBOX_HMAC_SECRET`, and `VILLAGOV_CORS_ALLOWED_ORIGINS`, then start:

```bash
docker compose -f docker-compose.prod.yml up --build -d
```

For daily PostgreSQL snapshots (`pg_dump -Fc`, `pg_restore --list` verification, and 14-day retention):
- Linux / cron: `./ops/backup-postgres.sh` (restore with `./ops/restore-postgres.sh backups/<file>.dump`)
- Windows PowerShell: `.\ops\backup-postgres.ps1`

## Further reading

- Design spec: `docs/design/2026-12-30-villagov-design.md`
- Implementation plan: `docs/plans/2026-12-30-villagov-implementation-plan.md`
- PostgreSQL query plans: `docs/benchmarks/explain-analyze.md`
- k6 load report: `docs/benchmarks/k6-report.md`
