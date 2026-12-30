# Villagov — Sapanca Villa & Bungalov Rezervasyon, Kapora Defteri ve Mutabakat Motoru Tasarım Dokümanı

**Tarih:** 2026-12-30  
**Sahip:** Kazım Enes Ayan  
**Durum:** İncelemeden Geçti (Kullanıcı Onayı Bekliyor)

---

## 1. Amaç ve Gerekçe (Intent & Why)
Sapanca’daki villa ve bungalov işletmeleri hafta sonu ve bayram dönemlerinde Instagram DM, WhatsApp, telefon ve web kanallarından eşzamanlı talep alır. Manuel Excel takibi üç ciddi operasyonel soruna yol açar: (1) aynı tarih aralığı için çift rezervasyon (overbooking), (2) "15 dk içinde kapora atacağım" diyen müşteriler için kilitlenen tarihlerin ödeme gelmediğinde boşa çıkmaması, (3) %30 kapora, girişte kalan ödeme, iptal/iade, aracı komisyonu ve gün sonu banka hareketleri arasındaki mutabakat uyuşmazlıkları.

**Villagov**, bu gerçek domain problemini üretim kalitesinde backend mühendisliği desenleriyle çözen bir rezervasyon, çift taraflı kapora defteri ve banka mutabakat motorudur. Mevcut CV’deki (`PresentAI` ve `bist-quant` sonrası) tüm teknik eksikleri — **Java 21/Spring Boot 3, PostgreSQL 16 (GiST, Flyway migration, `EXPLAIN ANALYZE`), Redis 7, eşzamanlılık/idempotency, transactional outbox, Docker Compose, GitHub Actions CI ve `k6` yük testi** — tek bir bütünleşik hikâyede kapatır.

---

## 2. Hedefler, Hedef Dışılar ve Kaçınılacaklar

### Hedefler (Faz 1 — Çekirdek Backend Motoru)
1. **Sıfır Çift Rezervasyon Garantisi:** Eşzamanlı yüzlerce istek altında dahi aynı tesis için çakışan `[check_in, check_out)` tarih aralığına yalnızca 1 aktif kayıt (`HOLD`, `CONFIRMED`, `PAID_IN_FULL`) izni vermek.
2. **Süreli Kapora Kilidi (Hold TTL) ve Otomatik Serbest Bırakma:** Ödeme süresi dolan `HOLD` kayıtlarını (devam eden ödemeleri bozmadan) `EXPIRED` durumuna geçirip tarih aralığını serbest bırakmak.
3. **Idempotent API & Belirsiz Banka Durumu Yönetimi:** Tekrarlayan ağ isteklerinde çift kayıt/çift çekim üretmemek; banka zaman aşımında `PENDING → UNKNOWN → SUCCEEDED/FAILED` durum makinesiyle sorgulama yaparak belirsizliği çözmek.
4. **Append-Only Çift Taraflı Defter (Double-Entry Ledger):** Tüm kapora, kalan ödeme, acente komisyonu ve iadeleri `NUMERIC(12,2)` (Java `BigDecimal`) ile değiştirilemez kayıtlar olarak tutmak ve her commit’te global `SUM(debit) == SUM(credit)` değişmezini garanti etmek.
5. **Transactional Outbox & Gün Sonu Mutabakat:** Olay teslimatını `FOR UPDATE SKIP LOCKED` + lease + exponential backoff/jitter + DLQ ile güvenilir kılmak; gün sonu banka dökümünü (CSV/JSON) banka kanallı defter kayıtlarıyla karşılaştırıp tüm sapmaları sınıflandırmak.
6. **Tek Komutla Çalıştırma & Ölçülebilir Kanıt:** `docker compose up --build` ile PostgreSQL 16, Redis 7 ve Villagov API’yi ayağa kaldırmak; Testcontainers entegrasyon/concurrency testleri, `EXPLAIN ANALYZE` indeks raporu, `k6` yük testi sonuçları ve GitHub Actions CI ile tüm iddiaları ölçülebilir veriye dayandırmak.

### Hedef Dışılar (Faz 1 Kapsam Dışı)
- Gerçek banka/iyzico canlı POS entegrasyonu veya gerçek WhatsApp/SMS API maliyeti (yerine hata enjekte edilebilir deterministik **Mock Banka/POS Gateway** kullanılır).
- Faz 1’de React/frontend arayüzü (Swagger/OpenAPI UI yeterlidir; minimal takvim & mutabakat paneli Faz 2 olarak opsiyoneldir).
- Çok kiracılı (multi-tenant) SaaS kullanıcı yönetimi veya ücretli bulut barındırma (0 TL bütçe).

### Kaçınılacaklar (Anti-Goals)
- Çakışma kontrolünü yalnızca uygulama katmanında `SELECT` + `INSERT` ile yapmak (race condition açığı).
- Parasal değerlerde `double`/`float` kullanmak.
- Redis’i doğruluk kaynağı (source of truth) yapmak (doğruluk her zaman PostgreSQL kısıtlarında ve transaction’larında sağlanır; Redis yalnızca rate limiting ve kısa TTL okuma önbelleğidir).
- Ölçülmemiş performans rakamlarını README veya CV’ye yazmak.
- `"Exactly-once"` iddiasında bulunmak (sistem `"at-least-once teslimat + idempotent işleme"` sağlar).

---

## 3. Kısıtlar ve Ortam Önkoşulları
- **Bütçe:** 0 TL (tamamen açık kaynak araçlar + yerel Docker Compose + ücretsiz GitHub Actions).
- **Hedef Süre:** 3–4 hafta (Faz 1 çekirdek).
- **Yerel Makine Durumu:** Makinede `JDK 25` (`C:\Program Files\Java\jdk-25.0.5.1`) ve `Git` mevcut; `Docker Desktop` kurulu değil. Kodlamaya başlarken ücretsiz **Docker Desktop** kurulacak; proje Maven Wrapper (`./mvnw`) ile çalışacağı için ayrıca Maven kurulumu gerekmeyecek.
- **Java Hedef Sürümü:** Bytecode hedefi **Java 21 LTS** (`--release 21`), Docker imajı `eclipse-temurin:21-jre`.
- **İş Zaman Dilimi (`business_date` & iptal eşiği):** `Europe/Istanbul` (UTC+3). Veritabanındaki tüm zaman damgaları UTC `TIMESTAMPTZ` olarak saklanır, gün kesimleri `Europe/Istanbul` üzerinden hesaplanır.

---

## 4. Değerlendirilen Mimari Yaklaşımlar (Approaches)

| Yaklaşım | Artıları | Ödünleşimler | Karar |
|---|---|---|---|
| **Yaklaşım 1: Java 21 + Spring Boot 3 + PostgreSQL 16 + Redis 7 + Flyway + Testcontainers + k6** | Mevcut 2 Python/FastAPI projesinin yanına güçlü bir Java backend kanıtı ekler; Türkiye banka/fintech/e-ticaret stajlarında en yüksek sinyal; güçlü tip sistemi ve Testcontainers ekosistemi. | Spring Boot öğrenme eğrisi nedeniyle ~1 hafta ek süre (3–4 hafta). | **SEÇİLDİ** *(Mühendislik tercihimiz olarak seçildi.)* |
| **Yaklaşım 2: Python + FastAPI + SQLAlchemy 2 + Alembic + PostgreSQL 16 + Redis 7 + k6** | Bilinen yığınla 2–3 haftada daha hızlı bitiş. | CV’deki 3 projenin tamamı Python/FastAPI olur; Java becerisi projesiz kalır. | Elendi |

---

## 5. Sistem Mimarisi ve Bileşenler

```text
[Client / Swagger / k6]
          |
          v
[Spring Boot 3 API (Java 21)]
   |-- Redis Rate Limiter (Sliding/Fixed Window per IP/Client)
   |-- Availability Cache (Redis, short TTL, invalidated on commit)
   |-- Idempotency Service (PostgreSQL UNIQUE + Request Hash, Stripe-style IN_PROGRESS)
   |
   +--> [PostgreSQL 16 (Source of Truth)]
   |       |-- properties
   |       |-- reservations (daterange + GiST partial EXCLUDE constraint)
   |       |-- idempotency_keys
   |       |-- payment_intents (DEPOSIT / REMAINDER / REFUND; settled_at)
   |       |-- ledger_accounts + ledger_entries + ledger_lines (Append-Only)
   |       |-- outbox_events (FOR UPDATE SKIP LOCKED + Lease)
   |       |-- reconciliation_runs + reconciliation_mismatches
   |
   +--> [Background Workers (Spring Scheduled)]
           |-- Hold Expiry Sweeper (skips reservations with PENDING/UNKNOWN deposit)
           |-- Payment & Refund Worker / Poller (executes queued REFUND & polls UNKNOWN)
           |-- Outbox Dispatcher (SKIP LOCKED, lease, exponential backoff + jitter, DLQ)
           |-- Mock Bank / POS Gateway (deterministic fault injection modes)
```

---

## 6. Veri Modeli (PostgreSQL 16 + Flyway Migrations)

Tüm parasal sütunlar `NUMERIC(12,2)` (TL), tüm zaman damgaları `TIMESTAMPTZ` (UTC), birincil anahtarlar `UUID` olarak tanımlanır.

1. **`properties`**
   - `id UUID PK`, `code VARCHAR(32) UNIQUE NOT NULL`, `name VARCHAR(120) NOT NULL`, `district VARCHAR(64) NOT NULL`, `max_guests SMALLINT NOT NULL`, `nightly_rate_try NUMERIC(12,2) NOT NULL CHECK (nightly_rate_try > 0)`, `deposit_ratio NUMERIC(4,2) NOT NULL DEFAULT 0.30 CHECK (deposit_ratio > 0 AND deposit_ratio <= 1.00)`, `active BOOLEAN NOT NULL DEFAULT TRUE`, `created_at TIMESTAMPTZ NOT NULL`.
2. **`reservations`**
   - `id UUID PK`, `property_id UUID NOT NULL REFERENCES properties(id)`, `guest_name VARCHAR(120) NOT NULL`, `guest_phone VARCHAR(32) NOT NULL`, `channel VARCHAR(24) NOT NULL` (`WHATSAPP`, `INSTAGRAM`, `WEB`, `PHONE`, `AGENCY`), `agency_commission_ratio NUMERIC(4,2) NOT NULL DEFAULT 0.00 CHECK (agency_commission_ratio >= 0 AND agency_commission_ratio <= 0.50)` (`AGENCY` kanalında varsayılan `0.10`, diğerlerinde `0.00`), `stay_period DATERANGE NOT NULL` (yarı açık `[check_in, check_out)`, `CHECK (lower_inc(stay_period) AND NOT upper_inc(stay_period) AND NOT isempty(stay_period))`), `status VARCHAR(24) NOT NULL` (`HOLD`, `CONFIRMED`, `PAID_IN_FULL`, `EXPIRED`, `CANCELLED`), `total_amount_try NUMERIC(12,2) NOT NULL`, `deposit_amount_try NUMERIC(12,2) NOT NULL`, `hold_expires_at TIMESTAMPTZ`, `version BIGINT NOT NULL DEFAULT 0`, `created_at TIMESTAMPTZ NOT NULL`, `updated_at TIMESTAMPTZ NOT NULL`.
   - **Kritik Kısıt (`btree_gist`):**
     ```sql
     CREATE EXTENSION IF NOT EXISTS btree_gist;
     ALTER TABLE reservations
       ADD CONSTRAINT uq_reservations_no_overlap
       EXCLUDE USING gist (
         property_id WITH =,
         stay_period WITH &&
       )
       WHERE (status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL'));
     ```
     *Not:* `[2026-07-10, 2026-07-12)` ile `[2026-07-12, 2026-07-14)` çakışmaz; çıkış günü yeni giriş yapılabilir.
   - **Kısmi İndeks:** `CREATE INDEX idx_reservations_expiring_holds ON reservations (hold_expires_at) WHERE status = 'HOLD';`
3. **`idempotency_keys`**
   - `id UUID PK`, `scope VARCHAR(64) NOT NULL` (`CREATE_HOLD`, `PAY_RESERVATION`, `CANCEL_RESERVATION`), `idempotency_key VARCHAR(128) NOT NULL`, `request_hash CHAR(64) NOT NULL` (SHA-256), `status VARCHAR(16) NOT NULL` (`IN_PROGRESS`, `COMPLETED`), `http_status SMALLINT`, `response_body JSONB`, `created_at TIMESTAMPTZ NOT NULL`, `expires_at TIMESTAMPTZ NOT NULL`.
   - `UNIQUE (scope, idempotency_key)`.
4. **`payment_intents`**
   - `id UUID PK`, `reservation_id UUID NOT NULL REFERENCES reservations(id)`, `kind VARCHAR(24) NOT NULL` (`DEPOSIT`, `REMAINDER`, `REFUND`), `amount_try NUMERIC(12,2) NOT NULL CHECK (amount_try > 0)`, `method VARCHAR(16) NOT NULL` (`IBAN`, `POS`, `CASH`), `provider_tx_id VARCHAR(64) UNIQUE`, `status VARCHAR(16) NOT NULL` (`PENDING`, `UNKNOWN`, `SUCCEEDED`, `FAILED`), `failure_reason VARCHAR(255)`, `settled_at TIMESTAMPTZ`, `version BIGINT NOT NULL DEFAULT 0`, `created_at TIMESTAMPTZ NOT NULL`, `updated_at TIMESTAMPTZ NOT NULL`.
   - **Tekil Ödeme Korumaları:**
     - `CREATE UNIQUE INDEX uq_payment_intents_active_deposit ON payment_intents (reservation_id) WHERE kind = 'DEPOSIT' AND status IN ('PENDING', 'UNKNOWN', 'SUCCEEDED');`
     - `CREATE UNIQUE INDEX uq_payment_intents_active_remainder ON payment_intents (reservation_id) WHERE kind = 'REMAINDER' AND status IN ('PENDING', 'UNKNOWN', 'SUCCEEDED');`
   - **Mutabakat İndeksi:** `CREATE INDEX idx_payment_intents_settled_bank ON payment_intents (settled_at) WHERE status = 'SUCCEEDED' AND method IN ('IBAN', 'POS');`
5. **`ledger_accounts`, `ledger_entries`, `ledger_lines` (Append-Only Çift Taraflı Defter)**
   - Sabit hesap kodları (`Flyway` seed — yalnızca aktif kullanılan hesaplar, ölü hesap yok):
     - `BANK_CLEARING` (Asset — `IBAN` ve `POS` hareketleri)
     - `CASH_ON_HAND` (Asset — `CASH` hareketleri; banka mutabakatı dışında tutulur)
     - `DEPOSIT_LIABILITY` (Liability — henüz gelire dönüşmemiş kaporalar)
     - `BOOKING_REVENUE` (Revenue — kalan ödeme alındığında veya kesintili iptalde tanınan gelir)
     - `AGENCY_COMMISSION` (Expense — `AGENCY` kanalı komisyon gideri)
     - `AGENCY_PAYABLE` (Liability — acenteye ödenecek komisyon borcu)
   - `ledger_entries`: `id UUID PK`, `reference_type VARCHAR(32) NOT NULL`, `reference_id UUID NOT NULL`, `description VARCHAR(255) NOT NULL`, `created_at TIMESTAMPTZ NOT NULL`, `UNIQUE (reference_type, reference_id)`.
   - `ledger_lines`: `id UUID PK`, `entry_id UUID NOT NULL REFERENCES ledger_entries(id)`, `account_id UUID NOT NULL REFERENCES ledger_accounts(id)`, `debit_try NUMERIC(12,2) NOT NULL DEFAULT 0 CHECK (debit_try >= 0)`, `credit_try NUMERIC(12,2) NOT NULL DEFAULT 0 CHECK (credit_try >= 0)`, `CHECK ((debit_try > 0 AND credit_try = 0) OR (credit_try > 0 AND debit_try = 0))`.
   - **Değiştirilemezlik & Denge Kuralı:** `ledger_entries` ve `ledger_lines` üzerinde `UPDATE`/`DELETE` engelleyen PostgreSQL trigger + `DEFERRABLE INITIALLY DEFERRED` constraint trigger ile her commit’te `SUM(debit_try) = SUM(credit_try)` zorunluluğu.
6. **`outbox_events`**
   - `id UUID PK`, `aggregate_type VARCHAR(48) NOT NULL`, `aggregate_id UUID NOT NULL`, `event_type VARCHAR(64) NOT NULL`, `payload JSONB NOT NULL`, `status VARCHAR(16) NOT NULL` (`PENDING`, `PROCESSING`, `SENT`, `DEAD_LETTER`), `attempts SMALLINT NOT NULL DEFAULT 0`, `next_attempt_at TIMESTAMPTZ NOT NULL`, `locked_until TIMESTAMPTZ`, `last_error VARCHAR(512)`, `created_at TIMESTAMPTZ NOT NULL`.
   - **Kısmi İndeks:** `CREATE INDEX idx_outbox_pending_due ON outbox_events (next_attempt_at) WHERE status IN ('PENDING', 'PROCESSING');`
7. **`reconciliation_runs` & `reconciliation_mismatches`**
   - `reconciliation_runs`: `id UUID PK`, `business_date DATE NOT NULL`, `source_file_hash CHAR(64) UNIQUE NOT NULL`, `total_bank_records INT NOT NULL`, `total_ledger_records INT NOT NULL`, `matched_count INT NOT NULL`, `mismatch_count INT NOT NULL`, `duration_ms BIGINT NOT NULL`, `created_at TIMESTAMPTZ NOT NULL`.
   - `reconciliation_mismatches`: `id UUID PK`, `run_id UUID NOT NULL REFERENCES reconciliation_runs(id)`, `mismatch_type VARCHAR(32) NOT NULL` (`MISSING_IN_LEDGER`, `MISSING_IN_BANK`, `AMOUNT_MISMATCH`, `DIRECTION_MISMATCH`, `DUPLICATE_BANK_TX`), `provider_tx_id VARCHAR(64)`, `payment_intent_id UUID`, `bank_amount_try NUMERIC(12,2)`, `ledger_amount_try NUMERIC(12,2)`, `details JSONB NOT NULL`.

---

## 7. Temel İş Akışları, Durum Makineleri ve Muhasebe Kuralları

### 7.1. Idempotency Semantiği (Stripe Tarzı)
- Tüm yazma uçlarında (`holds`, `payments`, `cancel`) `Idempotency-Key` başlığı zorunludur.
- İstek başladığında `idempotency_keys` kaydı `(scope, key, request_hash, status='IN_PROGRESS')` olarak oluşturulur.
  - Aynı anahtar + farklı `request_hash` → **`409 Conflict (IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_PAYLOAD)`**.
  - Aynı anahtar + `status='IN_PROGRESS'` (60 saniyeden yeni) → hızlı ret: **`409 Conflict (IDEMPOTENCY_IN_PROGRESS)`** + `Retry-After: 1` başlığı (60 sn’den eski sahipsiz `IN_PROGRESS` kayıtlar devralınabilir).
  - Aynı anahtar + `status='COMPLETED'` → önbelleğe alınmış `http_status` ve `response_body` aynen döner (`202 Accepted` dâhil; istemci son durum için `GET /reservations/{id}` okur).
  - Deterministik iş hataları (`409 DATE_RANGE_UNAVAILABLE`, `422` doğrulama) transaction rollback’iyle anahtar kaydını temizler; istemci isteğini düzeltip yeniden gönderebilir.

### 7.2. Ön Rezervasyon (Hold) ve Çakışma Önleme
1. Redis rate limiter isteği kontrol eder (`429` aşılırsa).
2. Tek DB transaction içinde `idempotency_keys` doğrulanır, tutarlar (`BigDecimal`, `RoundingMode.HALF_UP`) hesaplanır ve `reservations` tablosuna `status='HOLD'`, `hold_expires_at = now() + 15 dk` (yapılandırılabilir) ile eklenir.
3. Çakışan aktif kayıt varsa PostgreSQL `23P01` fırlatır → API `409 Conflict (DATE_RANGE_UNAVAILABLE)` döner.
4. Aynı transaction’da `RESERVATION_HOLD_CREATED` outbox olayı yazılır, `idempotency_keys = COMPLETED` olur. Commit sonrası ilgili ayın Redis müsaitlik önbelleği silinir.

### 7.3. Kapora (`DEPOSIT`) ve Kalan Ödeme (`REMAINDER`) Akışı
- **Varlık hesabı seçimi:** `IBAN` ve `POS` → `BANK_CLEARING`; `CASH` → `CASH_ON_HAND` (`CASH` ödemeler Mock Banka’ya gitmeden tek transaction’da `SUCCEEDED` + `settled_at = now()` işlenir).
- **Banka kanallı ödemeler (`IBAN`/`POS`) — İki Transaction Kuralı (Harici çağrıda DB kilidi yok!):**
  - **Tx 1:** `idempotency_keys = IN_PROGRESS`, rezervasyon `FOR UPDATE` ile doğrulanır (`DEPOSIT` için `status=HOLD` ve `hold_expires_at > now()`; `REMAINDER` için `status=CONFIRMED` ve tutar tam olarak `total_amount_try - deposit_amount_try`), `payment_intents = PENDING` commit edilir.
  - **Mock Banka Çağrısı:** Deterministik `provider_tx_id` (`intent.id` tabanlı) ve opsiyonel `X-Mock-Bank-Mode` (`SUCCESS | DECLINED | TIMEOUT_WITH_DEBIT | TIMEOUT_NO_DEBIT`) ile çağrılır.
  - **Tx 2:**
    - `SUCCESS` → `payment_intents = SUCCEEDED`, `settled_at = now()`.
      - **`DEPOSIT` ise:** `reservations: HOLD → CONFIRMED`; defter kaydı: `DEBIT BANK_CLEARING (deposit)`, `CREDIT DEPOSIT_LIABILITY (deposit)`.
      - **`REMAINDER` ise:** `reservations: CONFIRMED → PAID_IN_FULL`; defter kaydı: `DEBIT BANK_CLEARING (remainder)` + `DEBIT DEPOSIT_LIABILITY (deposit)`, `CREDIT BOOKING_REVENUE (total)` — böylece `DEPOSIT_LIABILITY` sıfırlanır ve tam konaklama geliri tanınır. Eğer `channel = 'AGENCY'` ve `agency_commission_ratio > 0` ise aynı transaction’da komisyon kaydı atılır: `DEBIT AGENCY_COMMISSION`, `CREDIT AGENCY_PAYABLE`.
    - `DECLINED` → `payment_intents = FAILED` (rezervasyon mevcut durumunda kalır, süre dolmadıysa tekrar denenebilir).
    - `TIMEOUT_*` → `payment_intents = UNKNOWN`, `idempotency_keys = COMPLETED (202 Accepted)`.
- **Hold-Expiry vs. Devam Eden Ödeme Yarışı ve `EXPIRED` Kuralı:**
  - **Hold Expiry Sweeper**, üzerinde aktif `PENDING` veya `UNKNOWN` `DEPOSIT` intent’i bulunan `HOLD` kayıtlarını **atlar** (`NOT EXISTS ...`).
  - **`EXPIRED` uç durumdur (terminal):** Herhangi bir kenar senaryoda `EXPIRED` olmuş bir rezervasyon için geç bir banka tahsilatı (`TIMEOUT_WITH_DEBIT`) tespit edilirse rezervasyon yeniden `CONFIRMED` yapılmaz; önce gelen banka parası deftere kaydedilir (`DEBIT BANK_CLEARING`, `CREDIT DEPOSIT_LIABILITY` — böylece gün sonu mutabakatı hatalı `MISSING_IN_LEDGER` üretmez), hemen ardından otomatik bir `PENDING` `REFUND` intent’i ve `LATE_PAYMENT_REFUND_QUEUED` outbox olayı oluşturulur.

### 7.4. İptal ve İade Politikası (`Europe/Istanbul` Takvimine Göre)
- Giriş günü ve sonrasında (`today_istanbul >= check_in`) iptal **reddedilir (`409 Conflict — CANCELLATION_AFTER_CHECKIN_NOT_ALLOWED`)**.
- Giriş tarihinden önce iptal (`POST /api/v1/reservations/{id}/cancel`, `CONFIRMED` veya `PAID_IN_FULL` için):
  - **Tx 1 (Anında Tarih Serbest Bırakma):** Rezervasyon `CANCELLED` yapılır (GiST kısıtından anında çıkar, tarihler tekrar satışa açılır). İade tutarı hesaplanır:
    - Girişe **≥ 7 gün** kala: Kapora %100 + (varsa) kalan ödeme %100 iade.
    - Girişe **< 7 gün** kala: Kapora %50 iade + kapora %50 iptal geliri (`BOOKING_REVENUE`) + (varsa) ödenmiş kalan ödeme %100 iade.
  - `IBAN`/`POS` iadeleri için `PENDING` `REFUND` intent’i kuyruğa alınır ve `RESERVATION_CANCELLED` outbox olayı yazılır.
  - **Background Refund Worker:** Kuyruktaki `PENDING` `REFUND` intent’lerini Mock Banka üzerinden aynı `PENDING → UNKNOWN → SUCCEEDED/FAILED` akışıyla işler; `SUCCEEDED` olduğunda `settled_at = now()` set eder ve ters defter kaydını (`DEBIT DEPOSIT_LIABILITY` / `DEBIT BOOKING_REVENUE`, `CREDIT BANK_CLEARING`, varsa acente komisyon iptali) yazar.

### 7.5. Outbox İşleyici ve Süre Dolumu Tarayıcısı
- **Hold Expiry Sweeper:** Her 15 saniyede süresi dolmuş ve aktif `PENDING`/`UNKNOWN` ödemesi olmayan `HOLD` kayıtlarını `FOR UPDATE SKIP LOCKED LIMIT 100` ile `EXPIRED` yapar, `RESERVATION_EXPIRED` outbox olayı yazar ve Redis cache’i temizler.
- **Unknown Payment & Refund Worker:** `UNKNOWN` ödeme/iadeleri Mock Banka’nın `GET /status/{provider_tx_id}` ucundan sorgular; `PENDING` iadeleri bankaya gönderir.
- **Outbox Dispatcher:** `FOR UPDATE SKIP LOCKED` ile batch alır, `locked_until = now() + 30s` lease koyar, DB transaction’ını kapatıp simüle webhook alıcısına HMAC-SHA256 imzalı HTTP çağrısı yapar; hata durumunda `attempts++`, `next_attempt_at = now() + 2^attempts + jitter`, `attempts >= 5` ise `DEAD_LETTER` işaretler.

### 7.6. Gün Sonu Banka Mutabakatı
- `POST /api/v1/reconciliation/runs` belirli bir `business_date` (`Europe/Istanbul` 00:00–24:00) için banka dökümünü (CSV veya JSON: `provider_tx_id`, `amount_try`, `tx_type` [`CREDIT` | `DEBIT`]) alır.
- Dosya SHA-256 hash’i `UNIQUE` kısıtı ile aynı dökümün iki kez işlenmesini engeller.
- O günün `Europe/Istanbul` penceresinde `settled_at` değeri düşen tüm `SUCCEEDED` ve banka kanallı (`method IN ('IBAN', 'POS')`) `DEPOSIT`/`REMAINDER` (`CREDIT`) ve `REFUND` (`DEBIT`) kayıtlarıyla karşılaştırır; `CASH` kayıtları hariç tutulur.
- 5 sapma tipini sınıflandırır: `MISSING_IN_LEDGER`, `MISSING_IN_BANK`, `AMOUNT_MISMATCH`, `DIRECTION_MISMATCH`, `DUPLICATE_BANK_TX`.

---

## 8. API Uç Noktaları Özeti (v1)
- `POST /api/v1/properties` — Yeni villa/bungalov oluşturma
- `GET /api/v1/properties/{id}/availability?from=YYYY-MM-DD&to=YYYY-MM-DD` — Müsaitlik takvimi (Redis cache)
- `POST /api/v1/reservations/holds` — Süreli ön rezervasyon (`Idempotency-Key`)
- `GET /api/v1/reservations/{id}` — Rezervasyon + ödeme intent’leri + defter özeti
- `POST /api/v1/reservations/{id}/payments` — Kapora (`DEPOSIT`) veya kalan (`REMAINDER`) ödeme (`Idempotency-Key`)
- `POST /api/v1/reservations/{id}/cancel` — İptal ve iade kuyruklama (`Idempotency-Key`)
- `POST /api/v1/reconciliation/runs` — Gün sonu banka dökümü mutabakatı
- `GET /api/v1/reconciliation/runs/{runId}` — Mutabakat raporu ve sapmalar
- `GET /api/v1/ledger/trial-balance` — Hesap bazlı borç/alacak mizanı ve global denge kontrolü
- `GET /actuator/health` ve `GET /swagger-ui.html`

---

## 9. Doğrulama, Test ve Ölçüm Planı
1. **Testcontainers (Gerçek PostgreSQL 16 + Redis 7) Entegrasyon ve Eşzamanlılık Testleri:**
   - 50 eşzamanlı çakışan `HOLD` isteği → tam 1 adet `201`, 49 adet `409 DATE_RANGE_UNAVAILABLE`, DB’de 1 aktif hold.
   - 50 eşzamanlı aynı `Idempotency-Key` isteği → DB’de tam 1 kayıt; 1 başarılı + diğerleri ya önbellekli aynı yanıt ya `409 IDEMPOTENCY_IN_PROGRESS`; farklı payload + aynı key → `409`.
   - Hold-expiry vs. ödeme yarışı (`PENDING`/`UNKNOWN` varsa sweeper’ın atladığı, geç `TIMEOUT_WITH_DEBIT` durumunda defter + otomatik `REFUND` üretildiği).
   - `CONFIRMED → PAID_IN_FULL` tam gelir tanıma + `AGENCY` komisyon kaydı + `CASH` ödemenin banka mutabakatına karışmadığı testi.
   - İptal kuralları: `>= 7 gün`, `< 7 gün`, `check_in` ve sonrası (`409`).
   - Outbox çoklu worker `SKIP LOCKED` + lease süresi dolumu + DLQ testi.
   - 10.000+ sentetik kayıt ve 5 sapma tipinin enjekte edildiği mutabakat doğruluk ve süre testi.
   - Global defter değişmezi: tüm testlerin sonunda `SUM(debit_try) == SUM(credit_try)` ve `UPDATE`/`DELETE` denemelerinin trigger tarafından reddedildiği.
2. **`EXPLAIN ANALYZE` İndeks Raporu:** Kısmi indeks öncesi/sonrası gerçek sorgu planları (`docs/benchmarks/explain-analyze.md`).
3. **`k6` Yük Testleri:** (a) Peak hafta sonu tek villaya yoğun yarış, (b) Çoklu villa karma akış — gerçek ölçülen `req/s`, `p95`, `0` çift rezervasyon ve `0` dengesiz defter kaydı (`docs/benchmarks/k6-report.md`).
4. **GitHub Actions CI:** Her push/PR’da `./mvnw verify` (birim + Testcontainers testleri).

---

## 10. Uygulayıcıya Bırakılan Detaylar (Left to the Builder)
- Domain-driven paket organizasyonu (`property`, `reservation`, `payment`, `ledger`, `outbox`, `reconciliation`, `common`).
- Spring Boot 3.x güncel minor sürümü ve `springdoc-openapi` / `Testcontainers` uyumlu bağımlılık sürümleri.
- `k6` script VU/süre parametrelerinin yerel CPU’ya göre kalibrasyonu (tekrar çalıştırılabilir komutlarla birlikte).
- RFC 7807 `ProblemDetail` hata yanıt şeması.
