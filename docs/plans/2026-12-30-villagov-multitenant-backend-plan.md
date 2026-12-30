# Villagov v2 Multi-Tenant Backend, Owner Portal API, Public Guest Links & Ops Implementation Plan

**Goal:** Transform Villagov from a single-tenant internal API into a multi-tenant, JWT-secured backend supporting `OPERATOR` and read-only `OWNER` roles, unauthenticated shareable guest links (`/api/v1/public/**`), operational notes/settings, and production `pg_dump` backup tooling.

**Architecture:** Flyway `V3__multitenancy_auth_and_public_links.sql` introduces `tenants`, `users`, and `owner_property_access`, backfills `tenant_id` across all domain tables, and drops `DEFAULT` so every insert explicitly supplies `tenant_id`. A stateless HS256 `JwtService` + `OncePerRequestFilter` (`AuthFilter`) + `TenantContext` enforces tenant isolation and role boundaries while rendering RFC 7807 `ProblemDetail` errors.

**Tech Stack:** Java 21, Spring Boot 3.4.5, `spring-security-crypto` (`BCryptPasswordEncoder`), PostgreSQL 16, Redis 7, Flyway, Testcontainers, k6.

**Spec:** `docs/design/2026-12-30-villagov-ui-and-multitenant-design.md` (§6–§7)

## Global Constraints
- `0 TL` cost rule: no paid external auth, storage, or messaging services.
- All 18 existing unit, concurrency, reconciliation, and `EXPLAIN ANALYZE` tests must continue passing under real JWT authentication and `NOT NULL` `tenant_id` enforcement.
- Every tenant-owned query and mutation takes `tenantId` from `TenantContext` (never from request JSON).
- `OWNER` role is strictly read-only (`403` on `/api/v1/**` operator routes and `403` on unassigned properties) and masks guest phone numbers.

## Tasks
- [x] **Task 1:** Add `spring-security-crypto`, write `V3__multitenancy_auth_and_public_links.sql`, and implement `com.villagov.auth` (`UserRole`, `AuthPrincipal`, `TenantContext`, `JwtService`, `AuthFilter`, `AuthService`, `AuthController`, `TenantController`, `OwnerManagementController`).
- [ ] **Task 2:** Thread `tenantId` through `IdempotencyService`, `PropertyRepository`/`Service`, `ReservationRepository`/`Service` (adding `notes` + `publicToken` + `PATCH /reservations/{id}/notes`), `PaymentIntentRepository`/`PaymentService`/`CancelService`, `LedgerService`, `OutboxService`, and `ReconciliationService`.
- [ ] **Task 3:** Implement `DashboardController` (`GET /api/v1/dashboard/today`), `OwnerPortalService`/`Controller` (`GET /api/v1/owner/overview` with cross-month day proration & masked phones), and `PublicBookingController` (`/api/v1/public/properties/{slug}`, `/holds`, `/reservations/{publicToken}`).
- [ ] **Task 4:** Add `DemoDataSeeder` (`villagov.seed.enabled`), update `k6/*.js` with `/api/v1/auth/register` token setup, and add `docker-compose.prod.yml`, `.env.example`, and `ops/backup-postgres.{sh,ps1}` + `ops/restore-postgres.sh`.
- [ ] **Task 5:** Update `AbstractIntegrationTest` + raw-SQL benchmark tests for `tenant_id`, add `MultiTenantAuthOwnerAndPublicIntegrationTest` covering cross-tenant isolation, `OWNER` 403/masking/proration, and public token flows, run `mvn -B verify`, commit, and sync `C:\Users\ayann\Desktop\VILLAGOV`.
