# Villagov Implementation Plan

> **For agentic workers:** Implementing task-by-task following the approved design spec.

**Goal:** Build **Villagov**, a Java 21 + Spring Boot 3 + PostgreSQL 16 + Redis 7 Sapanca villa/bungalow reservation, append-only double-entry deposit ledger, transactional outbox, and end-of-day bank reconciliation engine with Testcontainers concurrency tests, `EXPLAIN ANALYZE` report, `k6` load tests, Docker Compose, and GitHub Actions CI.

**Architecture:** Clean domain-driven Spring Boot 3 REST API backed by PostgreSQL 16 (`btree_gist` partial exclusion constraint on `[check_in, check_out)` `daterange`, Flyway migrations, append-only double-entry ledger with DB triggers, Stripe-style idempotency keys, `FOR UPDATE SKIP LOCKED` transactional outbox) and Redis 7 (rate limiting + short-TTL availability cache).

**Tech Stack:** Java 21 LTS, Spring Boot 3.4.x, Spring Data JDBC / JDBC Template + Flyway, PostgreSQL 16 (`btree_gist`), Redis 7, springdoc-openapi, JUnit 5 + Testcontainers, k6, Docker Compose, GitHub Actions.

**Spec:** `C:\Users\ayann\.gemini\antigravity\scratch\villagov\docs\design\2026-12-30-villagov-design.md`

## Global Constraints
- Bytecode target Java 21 (`--release 21`), Docker runtime `eclipse-temurin:21-jre`, 0 TL cost.
- All monetary columns `NUMERIC(12,2)` / Java `BigDecimal` (`RoundingMode.HALF_UP`).
- All timestamps UTC `TIMESTAMPTZ`; `business_date` and 7-day cancel threshold in `Europe/Istanbul`.
- Zero `SELECT`-then-`INSERT` double-booking assumptions: PostgreSQL GiST `EXCLUDE` enforces uniqueness on `status IN ('HOLD','CONFIRMED','PAID_IN_FULL')`.
- No DB transaction held open during external Mock Bank HTTP/gateway calls.
- Never claim `exactly-once` or unmeasured benchmarks.

## Review Focus (Pinned Edge Cases)
1. **50 concurrent overlapping holds** on the same villa/dates -> exactly 1 `201`, 49 `409 DATE_RANGE_UNAVAILABLE`.
2. **50 concurrent identical `Idempotency-Key` requests** -> exactly 1 DB record; 1 success + cached replays or `409 IDEMPOTENCY_IN_PROGRESS`; different payload -> `409`.
3. **Hold-expiry sweeper vs. in-flight payment** -> sweeper skips `HOLD` with `PENDING`/`UNKNOWN` deposit; late `TIMEOUT_WITH_DEBIT` on `EXPIRED` posts incoming ledger entry AND queues automatic `REFUND`.
4. **Full lifecycle accounting & cash separation** -> `CONFIRMED -> PAID_IN_FULL` zeros `DEPOSIT_LIABILITY` into `BOOKING_REVENUE`, accrues 10% `AGENCY_COMMISSION` on `AGENCY` channel, excludes `CASH` (`CASH_ON_HAND`) from bank reconciliation, enforces `SUM(debit) == SUM(credit)` and immutability triggers.
5. **Reconciliation over 10,000+ records** -> detects all 5 mismatch types (`MISSING_IN_LEDGER`, `MISSING_IN_BANK`, `AMOUNT_MISMATCH`, `DIRECTION_MISMATCH`, `DUPLICATE_BANK_TX`) using `Europe/Istanbul` `settled_at` boundaries and rejects duplicate file SHA-256.

---

## Tasks
- [ ] **Task 1: Project Scaffold & Docker Compose** (`pom.xml`, Maven Wrapper, `Dockerfile`, `docker-compose.yml`, `application.yml`, RFC 7807 `ProblemDetail` error handling, OpenAPI config, GitHub Actions CI workflow).
- [ ] **Task 2: Flyway Migrations & Schema Invariants** (`V1__init_schema.sql`: `btree_gist`, all tables, partial GiST exclusion constraint, partial unique indexes, append-only + balance-enforcing PostgreSQL triggers, fixed chart of accounts seed).
- [ ] **Task 3: Property, Availability Cache (Redis) & Rate Limiting** (`PropertyController`, `PropertyService`, Redis availability cache + invalidation, Redis sliding/fixed-window rate limiter).
- [ ] **Task 4: Idempotency Service & Reservation Hold / Expiry Sweeper** (`IdempotencyService`, `ReservationHoldService`, `HoldExpirySweeper` skipping `PENDING`/`UNKNOWN` deposits, `POST /holds`, `GET /reservations/{id}`).
- [ ] **Task 5: Double-Entry Ledger, Mock Bank Gateway, Payments (`DEPOSIT`/`REMAINDER`) & Cancellation (`REFUND`)** (`LedgerService`, `MockBankGateway`, `PaymentService`, `CancelService`, `PaymentAndRefundWorker`, `GET /ledger/trial-balance`).
- [ ] **Task 6: Transactional Outbox Dispatcher & End-of-Day Bank Reconciliation** (`OutboxDispatcher` with `FOR UPDATE SKIP LOCKED` + lease + backoff/jitter + HMAC + DLQ, `ReconciliationService` CSV/JSON + SHA-256 dedup + 5 mismatch types).
- [ ] **Task 7: Comprehensive Testcontainers Concurrency Suite, `EXPLAIN ANALYZE`, `k6` Load Tests & README** (full `./mvnw verify`, real `EXPLAIN ANALYZE` doc, real `k6` benchmark doc, clean README with architecture diagram & reproducible commands).
