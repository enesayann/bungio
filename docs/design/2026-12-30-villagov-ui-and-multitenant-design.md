# Villagov v2 — Web & Mobil Arayüz (PWA) + Çoklu İşletme Tasarım Dokümanı

**Tarih:** 2026-12-30  
**Durum:** Onay Bekliyor (Kodlamaya başlamadan önce inceleme için)  
**Kapsam:** Next.js App Router (Web + Mobil PWA) arayüzü + mevcut Spring Boot 3 backend'ine çoklu işletme (multi-tenant), rol bazlı yetkilendirme (`OPERATOR` / `OWNER`), okuma endpoint'leri ve kamuya açık misafir paylaşım linkleri eklenmesi.

---

## 1. Amaç ve Gerçek Kullanım Senaryosu

Villagov v1, rezervasyon çakışma önleme (`btree_gist` + `pg_advisory_xact_lock`), idempotency, çift taraflı muhasebe defteri, transactional outbox ve gün sonu banka mutabakatı motorunu tamamladı.

v2'nin amacı bu motoru **Sapanca'da fiilen villa/bungalov işleten gerçek kişilerin** (ör. işletmeciler ve kendi villasını işletmeciye emanet eden mülk sahipleri) her gün telefondan ve bilgisayardan kullanabileceği bir uygulamaya dönüştürmektir.

**Günlük saha akışı:**
1. İşletmeci WhatsApp veya telefondan tarih soran misafirle konuşurken telefonundaki Villagov PWA uygulamasını açar.
2. Takvimden boşluğu 2 saniyede görür, tek elle **15 saniyede** `HOLD` (ön rezervasyon) açar.
3. Tek dokunuşla **"WhatsApp'ta Özeti Paylaş"** der; misafire üye girişi gerektirmeyen canlı rezervasyon/kapora linki (`/r/{token}`) gider.
4. Misafir kaporayı gönderince işletmeci `IBAN` / `POS` / `CASH` tahsilatını işler; sistem takvimi kesinleştirir ve çift taraflı muhasebe kaydını oluşturur.
5. Mülk sahibi kendi hesabıyla girip yalnızca kendi villasının aylık doluluk oranını, dolu gecelerini ve gelir özetini salt-okunur takip eder.
6. İşletmeci gün sonunda banka ekstresini (CSV/JSON) yükleyip uyuşmazlıkları görür.

---

## 2. Hedefler, Kapsam Dışı (Non-Goals) ve Anti-Goals

### Hedefler (v2)
- **Tek kod tabanı, mobil-öncelikli Web + PWA:** Telefonda ("Ana Ekrana Ekle" ile) tam ekran uygulama deneyimi (alt navigasyon barı, ≥ 44×44 px dokunma hedefleri); masaüstünde sol menülü çoklu villa takvimi ve finans tabloları.
- **Çoklu İşletme ve Rol İzolasyonu:** Her işletmeci (`OPERATOR`) yalnızca kendi tesislerini, rezervasyonlarını, defterini ve mutabakatını görür. Mülk sahibi (`OWNER`) yalnızca kendisine atanmış tesislerin salt-okunur doluluk/gelir özetini görür.
- **Üyeliksiz Misafir Linkleri (SSR):**
  - `/v/[slug]`: Canlı müsaitlik takvimi + tesis kuralları + doğrudan `HOLD` talebi oluşturma.
  - `/r/[publicToken]`: Rezervasyon durumu, 15 dk kapora geri sayımı, ödeme/IBAN bilgisi, 7 gün iptal kuralı özeti ve tek tıkla işletmenin WhatsApp'ına yazma.
- **Sıfır maliyet (0 TL):** Ücretli SMS/WhatsApp API, App Store/Play Store hesabı veya ücretli bulut depolama gerektirmez.

### Kapsam Dışı (v3'e bırakılanlar)
- Çoklu işletme kamuya açık pazaryeri/arama vitrini (Airbnb tarzı).
- Gerçek sanal POS / PayTR / iyzico canlı entegrasyonu (tahsilatlar Villagov ödeme akışı ve isteğe bağlı geliştirici Mock Bank modu üzerinden işlenir).
- Ücretli WhatsApp Business Cloud API (yerine ücretsiz `wa.me` ön-doldurulmuş mesaj + paylaşım linki kullanılır).
- S3 / Cloudinary fotoğraf yükleme pipeline'ı (v2'de harici kapak görseli URL'si veya yerleşik Sapanca görsel şablonları kullanılır).
- Native iOS / Android mağaza derlemeleri.

### Anti-Goals (Asla Olmaması Gerekenler)
- Bir işletmenin veya mülk sahibinin başka bir işletmenin verisine (API veya UI üzerinden) erişebilmesi.
- Mevcut v1 backend invariant'larının (0 çift rezervasyon, değiştirilemez dengeli defter, 13 entegrasyon testi) zayıflaması.
- Mobilde (375 px) yatay taşan tablolar, okunaksız küçük butonlar veya çift dokunmada mükerrer ödeme oluşması.

---

## 3. Mimari Yaklaşım Karşılaştırması

| Yaklaşım | Artıları | Ödünleşimler | Karar |
|---|---|---|---|
| **A. Next.js (App Router) + TypeScript + Tailwind CSS + PWA** | Tek kod tabanıyla mobil PWA + geniş masaüstü paneli; `/v/[slug]` ve `/r/[token]` sayfalarında SSR sayesinde WhatsApp'ta temiz link önizlemesi; BFF Route Handler ile HttpOnly cookie güvenliği (JWT `localStorage`'da tutulmaz, tarayıcı CORS sorunu çıkmaz); 0 TL. | App Store / Play Store'da ayrı native uygulama olmaz (PWA olarak ana ekrana eklenir). | **Seçildi** |
| **B. React + Vite (SPA) + PWA** | Daha hafif istemci derlemesi. | SSR olmadığı için WhatsApp misafir linklerinde dinamik önizleme kartı çıkmaz; ileride vitrin büyürse taşınması gerekir. | Elendi |
| **C. Expo (React Native + Web)** | Native mağaza çıktısı verir. | Masaüstü çoklu villa takvimi ve CSV mutabakat tablolarında hantal kalır; Apple Developer hesabı ücretli (0 TL kuralına ters). | Elendi |

---

## 4. Görsel Tasarım Sistemi (Web + Mobil)

**Tasarım dili:** Sapanca doğa sıcaklığı + net operasyonel finans hiyerarşisi. Modüler kartlar, 1 px ince taş rengi kenarlıklar, yüksek kontrast, parasal kolonlarda kaymayan `tabular-nums` rakamlar. Emoji ikon kullanılmaz; tüm ikonlar **Lucide React** SVG setinden seçilir.

### Renk Tokenları (WCAG AA ≥ 4.5:1 Kontrast)
- **Primary (Sapanca Çam Yeşili):** `#14532D` (hover `#166534`, üzeri `#FFFFFF`)
- **Accent / CTA (Sıcak Ahşap Kehribar):** `#B45309` (üzeri `#FFFFFF`)
- **Sayfa Arka Planı (Sıcak Taş Fildişi):** `#FAFAF9`
- **Kart Yüzeyi:** `#FFFFFF`, Kenarlık: `#E7E5E4`, Muted Yüzey: `#F5F5F4`
- **Metin:** Ana `#1C1917`, İkincil `#57534E`
- **Durum Rozetleri (her zaman ikon + Türkçe etiketle birlikte; yalnızca renk kullanılmaz):**
  - `HOLD` (Kapora Bekliyor): `#FEF3C7` zemin / `#92400E` metin + canlı geri sayım
  - `CONFIRMED` (Kapora Alındı): `#DCFCE7` zemin / `#166534` metin
  - `PAID_IN_FULL` (Tamamı Ödendi): `#CCFBF1` zemin / `#115E59` metin
  - `UNKNOWN` (Banka Sorgulanıyor): `#E0E7FF` zemin / `#3730A3` metin
  - `CANCELLED` / `EXPIRED`: `#F5F5F4` zemin / `#57534E` metin (hata/iptal vurgusu `#DC2626`)

### Tipografi (`latin-ext` Tam Türkçe Destekli)
- **Arayüz ve Başlıklar:** `Plus Jakarta Sans` (`400, 500, 600, 700`)
- **Tutarlar, Tarihler, Rezervasyon Kodları, Sayaçlar:** `JetBrains Mono` (`tabular-nums`) — `18.500,00 ₺` gibi tutarların kolonlarda hizalı durması için.
- **Mobil Taban Boyutu:** Gövde en az `16px` (iOS input auto-zoom engellenir).

### Responsive Kırılımlar ve Navigasyon
- **Mobil (`375px – 1023px`):**
  - Sabit alt navigasyon barı (en fazla 5 sekme, ikon + etiket, `min-h-[48px]`, safe-area uyumlu): **Bugün**, **Takvim**, **Rezervasyon**, **Finans**, **Tesisler**.
  - Birincil işlem için sağ altta erişilebilir **`+ Hızlı Rezervasyon`** butonu; tüm formlar mobil uyumlu Bottom Sheet / Drawer olarak açılır.
  - Tüm listeler tablo yerine kart düzeninde akar; yatay taşma (`overflow-x`) olmaz.
- **Masaüstü (`1024px+`):**
  - Sabit sol sidebar (`240px`) + üst özet çubuğu (işletme adı, rol rozeti, `+ Hızlı Rezervasyon` CTA, çıkış).
  - Takvim ekranında çoklu villa yatay Gantt ızgarası; finans/mutabakat ekranlarında sıralanabilir geniş tablolar.
- **Erişilebilirlik & Hareket:** Görünür klavye focus halkaları (`2px`), `prefers-reduced-motion` desteği, `min-h-dvh`, tüm form hataları ilgili alanın altında `aria-describedby` ile gösterilir.

---

## 5. Ekran Akışları ve Bilgi Mimarisi

### A. Giriş ve Kayıt (`/login`, `/register`)
- `/login`: E-posta + şifre girişi. Başarılı girişte `OPERATOR` -> `/`, `OWNER` -> `/owner` yönlendirilir.
- `/register`: Yeni işletme hesabı oluşturma (İşletme Adı, Yetkili Ad Soyad, E-posta, Şifre, WhatsApp Telefonu, Opsiyonel IBAN).
- Yerel demo/geliştirme ortamında hızlı deneme için 2 hazır test hesabı (1 İşletmeci + 1 Mülk Sahibi) giriş kartının altında tek tıkla doldurulabilir bilgi olarak gösterilir (sadece `NEXT_PUBLIC_DEMO_HINTS=true` iken).

### B. İşletmeci Paneli (`OPERATOR` Rolü)
1. **Bugün (`/`):**
   - Üstte 4 KPI kartı: Bugün Giriş, Bugün Çıkış, Kapora Bekleyen (`HOLD`), Bu Ay Tahsilat (`₺`).
   - **Acil Takip Listesi:** Süresi dolmak üzere olan `HOLD` kayıtları (canlı geri sayım + tek tık "Ödeme Al" / "WhatsApp Hatırlat") ve varsa `UNKNOWN` banka sorguları.
   - **Bugünün Giriş / Çıkış Kartları:** Misafir adı, villa, kanal rozeti (`WHATSAPP`, `INSTAGRAM`, `WEB`, `PHONE`, `AGENCY`), kalan bakiye durumu.
2. **Takvim (`/calendar`):**
   - **Masaüstü:** Satırlarda villalar, sütunlarda günler (14 gün / 30 gün geçişi). Her rezervasyon durumu rengiyle çubuk olarak görünür. Boş bir hücreye tıklamak o villa ve başlangıç tarihi ön-dolu şekilde **Hızlı Rezervasyon** çekmecesini açar.
   - **Mobil:** Üstte yatay kaydırılabilir villa seçici hapları + aylık takvim ızgarası (dolu günler işaretli, çıkış/giriş yarım gün çakışmazlığı görsel olarak net) + altta seçili günün rezervasyon kartları.
3. **Rezervasyonlar (`/reservations`) + Detay Çekmecesi:**
   - Durum filtresi (`Tümü`, `HOLD`, `CONFIRMED`, `PAID_IN_FULL`, `CANCELLED`, `EXPIRED`), kanal filtresi ve misafir adı/telefon araması.
   - **Hızlı Rezervasyon Formu (`+ Hızlı Rezervasyon`):** Villa, giriş-çıkış tarihi (seçilirken canlı müsaitlik ve toplam/kapora hesabı gösterilir), misafir adı, telefon, kanal (Acente seçilirse komisyon % alanı açılır). Form her açıldığında benzersiz bir `Idempotency-Key` üretir; çift tıklamada veya mobil internet kopup yeniden gönderimde mükerrer kayıt oluşmaz. Çakışma (`409 DATE_RANGE_UNAVAILABLE`) halinde anlaşılır Türkçe uyarı verir.
   - **Rezervasyon Detay Çekmecesi:**
     - Durum zaman çizelgesi + `HOLD` geri sayımı.
     - **WhatsApp'ta Paylaş (`wa.me`):** Misafirin telefonuna hazır Türkçe özet + `/r/{publicToken}` linkini açar; ayrıca "Linki Kopyala" butonu.
     - **Ödeme Kaydet:** `DEPOSIT` (HOLD iken) veya `REMAINDER` (CONFIRMED iken), yöntem (`IBAN` / `POS` / `CASH`), tutar otomatik dolu. (Gelişmiş açılır bölümde isteğe bağlı Mock Bank test modu: `SUCCESS`, `DECLINED`, `TIMEOUT_WITH_DEBIT`, `TIMEOUT_NO_DEBIT` — mülakat/demo için varsayılan kapalı, tek tıkla açılabilir.)
     - **Ön Rezervasyonu Serbest Bırak (`HOLD` iken):** Yanlış tarih girilen veya sahte kamu `HOLD` kayıtlarında 15 dakika beklemeden takvimi açmak için `POST /api/v1/reservations/{id}/release-hold` çağırır (aktif `PENDING`/`UNKNOWN` ödeme yoksa anında `EXPIRED` yapar; v1 iptal kuralını bozmaz).
     - **İptal Et (`CONFIRMED` / `PAID_IN_FULL` iken):** Onay penceresinde `Europe/Istanbul` saatine göre girişe **≥ 7 gün** (tam kapora iadesi) veya **< 7 gün** (**%50 kapora irat, %50 kapora iadesi**; `PAID_IN_FULL` durumunda kalan + %50 kapora iadesi — v1 `CancelService` kuralıyla birebir aynı) hesaplamasını kullanıcıya önceden gösterir.
4. **Finans ve Mutabakat (`/finance`):**
   - **Kasa & Mizan Sekmesi:** `BANK_CLEARING`, `CASH_ON_HAND`, `DEPOSIT_LIABILITY`, `BOOKING_REVENUE`, `AGENCY_COMMISSION`, `AGENCY_PAYABLE` hesap bakiyeleri + üstte **"Defter Dengeli (Borç = Alacak)"** doğrulama rozeti + son yevmiye hareketleri listesi.
   - **Gün Sonu Mutabakat Sekmesi:** Tarih (`Europe/Istanbul`) seçimi + CSV veya JSON banka ekstresi yükleme (örnek şablon indirme linkiyle) + geçmiş mutabakat koşuları listesi + koşu detayında 5 uyuşmazlık tipine (`MISSING_IN_BANK`, `MISSING_IN_LEDGER`, `AMOUNT_MISMATCH`, `DIRECTION_MISMATCH`, `DUPLICATE_BANK_TX`) göre filtrelenebilir tablo/kartlar.
5. **Tesisler, İşletme Ayarları & Mülk Sahipleri (`/properties`):**
   - **İşletme Profili Kartı:** İşletme adı, misafirlere gösterilecek **WhatsApp telefonu** ve **IBAN bilgisi** buradan güncellenir (`PATCH /api/v1/tenant`).
   - İşletmeye ait villa/bungalov kartları: kapasite, gecelik fiyat, kapora oranı, aktif/pasif durumu, kamuya açık link (`/v/{slug}`) kopyala & WhatsApp'ta paylaş, atanmış mülk sahipleri (erişim kaldırma butonuyla).
   - **Yeni Tesis Ekle / Düzenle** formu (ad, bölge, URL slug, kapasite, gecelik fiyat, kapora oranı, açıklama, opsiyonel kapak görseli URL'si).
   - **Mülk Sahibi Davet Et / Ata / Erişim Kaldır:** Ad soyad, e-posta, geçici şifre ve hangi villaları görebileceğini seçerek `OWNER` hesabı oluşturur veya mevcut mülk sahibine villa atar (`DELETE /api/v1/owners/{ownerId}/properties/{propertyId}` ile erişim geri alınabilir).

### C. Mülk Sahibi Görünümü (`OWNER` Rolü — `/owner`)
- Yalnızca kendisine atanmış villaları seçebilir; başka villalara veya finans/mutabakat/müşteri telefonlarına erişemez. Hesap menüsünden geçici şifresini değiştirebilir (`POST /api/v1/auth/change-password`).
- Ay seçici (`YYYY-MM`) + 4 net KPI kartı (hesaplama kuralları kesin tanımlıdır):
  - **Dolu Gece & Doluluk Oranı (%):** Yalnızca `CONFIRMED` ve `PAID_IN_FULL` rezervasyonlar sayılır (`HOLD` geçici olduğu için hariçtir). Ay sınırını aşan konaklamalar (ör. 29 Tem – 3 Ağu) yalnızca seçili ayın içine düşen gece sayısı kadar **gün bazlı (prorated)** hesaplanır.
  - **Onaylı Gelir (`₺`):** `CONFIRMED` + `PAID_IN_FULL` rezervasyonların o aya düşen gece oranıyla paylaştırılmış brüt tutarı (acente komisyonu varsa alt satırda net tutar ayrıca gösterilir).
  - **Bu Ay Tahsil Edilen (`₺`):** Seçili ay (`Europe/Istanbul`) içinde `payment_intents.status = 'SUCCEEDED'` ve `settled_at` tarihli gerçek nakit/banka tahsilatları toplamı (İşletmeci "Bu Ay Tahsilat" KPI'ı da aynı `settled_at` kuralını kullanır).
- Salt-okunur aylık doluluk takvimi + o aya temas eden rezervasyon listesi (misafir adı + maskelenmiş telefon `+90 5** *** 40 47`, tarih aralığı, durum, kanal, tutar).

### D. Kamuya Açık Misafir Sayfaları (Giriş Gerektirmez, SSR)
1. **Tesis Müsaitlik & Ön Rezervasyon (`/v/[slug]`):**
   - Villa kapak alanı (görsel URL yoksa Sapanca temalı temiz tipografik kapak), bölge, kapasite, gecelik fiyat, kapora oranı, giriş/çıkış ve 7 gün iptal kuralları.
   - Canlı takvim (dolu günler seçilemez). Misafir tarih seçer, anlık toplam + kapora tutarını görür; ad soyad + telefon girip **"15 Dakikalık Ön Rezervasyon Oluştur"** der -> doğrudan `/r/{publicToken}` sayfasına yönlenir.
2. **Misafir Rezervasyon Özeti (`/r/[publicToken]`):**
   - Canlı durum rozeti (`HOLD` ise dakika:saniye geri sayımı), villa adı, giriş-çıkış tarihleri, toplam/kapora/kalan tutarlar, işletmenin IBAN bilgisi (tanımlıysa) ve tek tık **"WhatsApp'tan İşletmeye Yaz"** (`wa.me`) butonu.
   - İptal ve iade politikası (`≥ 7 gün tam kapora iadesi; < 7 gün %50 kapora kesintisi, kalan tutar iade`) v1 motoruyla birebir uyumlu biçimde yazılır.

---

## 6. Backend Genişletme Tasarımı (Spring Boot 3 + Flyway V2)

Mevcut v1 çekirdeği bozulmadan, `V2__multitenancy_auth_and_public_links.sql` migration'ı ve ince bir güvenlik/okuma katmanı eklenir.

### Veritabanı Değişiklikleri (`V2`)
- `tenants (id UUID PK, name VARCHAR(160), slug VARCHAR(100) UNIQUE, whatsapp_phone VARCHAR(32), iban_info TEXT, created_at TIMESTAMPTZ)`
- `users (id UUID PK, tenant_id UUID FK -> tenants, email VARCHAR(255) UNIQUE, password_hash VARCHAR(255), full_name VARCHAR(160), role VARCHAR(16) CHECK (role IN ('OPERATOR','OWNER')), created_at TIMESTAMPTZ)`
- `owner_property_access (owner_user_id UUID FK -> users, property_id UUID FK -> properties, PRIMARY KEY (owner_user_id, property_id))`
- Varsayılan bir sistem tenant'ı (`00000000-0000-0000-0000-000000000001`) oluşturulur, mevcut satırlar bu tenant ile backfill edilir ve ardından **`DEFAULT` kaldırılarak** şu tablolarda zorunlu `tenant_id UUID NOT NULL REFERENCES tenants(id)` uygulanır (böylece `tenant_id` unutan herhangi bir sorgu/insert sessizce sızmak yerine anında hata verir):
  - `properties` (+ `slug VARCHAR(100) UNIQUE`, `description TEXT`, `cover_image_url TEXT`)
  - `reservations` (+ `public_token VARCHAR(64) UNIQUE NOT NULL`, `notes TEXT`)
  - `payment_intents`, `ledger_entries`, `reconciliation_runs`, `idempotency_keys`
- v2'de her `OWNER` hesabı tek bir işletmeye (`users.tenant_id`) bağlıdır (1:1).
- `idempotency_keys` tekil kısıtı `(tenant_id, scope, idempotency_key)` olarak güncellenir.
- `properties.code` tekilliği `(tenant_id, code)` olarak güncellenir (iki farklı işletme aynı `VILLA-1` kodunu kullanabilsin diye).
- `reconciliation_runs.source_file_hash` tekilliği `(tenant_id, source_file_hash)` olarak güncellenir.
- İndeksler: `idx_properties_tenant`, `idx_reservations_tenant_created`, `idx_payment_intents_tenant_settled`, `idx_ledger_entries_tenant_created`, `idx_reconciliation_tenant_date`.

### Kimlik Doğrulama ve Oturum Mimarisi
- **Backend:** Spring Security stateless JWT (HS256, `BCryptPasswordEncoder` şifre hash'i, `JwtService` + `JwtAuthenticationFilter`). Token payload'ı: `sub=userId`, `tenantId`, `role`, `email`, `exp` (24 saat).
- **v1 Testleri ve k6 Uyumu (Mühendislik Kararı):** Mevcut v1 entegrasyon testleri silinmez; `AbstractIntegrationTest` test işletmeci JWT'sini `TestRestTemplate` isteklerine otomatik ekler, `ExplainAnalyzeBenchmarkTest` ve `OutboxAndReconciliationIntegrationTest` içindeki ham SQL `INSERT`'lere `tenant_id` + `public_token` eklenir, `k6` script'leri `setup()` içinde `/api/v1/auth/login` ile token alır. Böylece hem tüm v1 invariant testleri gerçek JWT güvenlik katmanıyla çalışır hem de `tenant_id` zorunluluğu gevşetilmez.
- **Frontend BFF Proxy:** Tarayıcı doğrudan JWT tutmaz.
  - Next.js `/api/auth/login`, `/api/auth/register`, `/api/auth/logout` Route Handler'ları Spring Boot'tan aldığı JWT'yi `HttpOnly; SameSite=Lax; Path=/` cookie olarak yazar.
  - Next.js `/api/backend/[...path]` proxy'si cookie'den JWT'yi okuyup Spring Boot'a `Authorization: Bearer <token>` ile iletir (SSR Server Components de aynı cookie'yi doğrudan kullanır).
  - Sonuç: XSS ile token çalınma riski yok, tarayıcıda CORS ayarı karmaşası yok, Docker iç ağında (`http://villagov-api:8080`) doğrudan çalışır.
- **Yetkilendirme Kuralları:**
  - `/api/v1/auth/register`, `/api/v1/auth/login`, `/api/v1/public/**`, `/actuator/health`, `/swagger-ui/**`, `/v3/api-docs/**`: anonim erişime açık (rate-limit aktif).
  - `/api/v1/auth/me`, `/api/v1/auth/change-password`: giriş yapmış tüm roller (`OPERATOR` ve `OWNER`).
  - `/api/v1/owner/**`: yalnızca `OWNER` — her sorgu `owner_property_access` JOIN'i ile zorunlu filtrelenir.
  - Diğer tüm `/api/v1/**` uçları: yalnızca `OPERATOR` rolü; her sorgu ve yazma işlemi JWT'den gelen `tenantId` ile filtrelenir (request body'den `tenantId` kabul edilmez).

### Yeni / Güncellenen API Uçları
- `POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `GET /api/v1/auth/me`, `POST /api/v1/auth/change-password`
- `GET /api/v1/tenant`, `PATCH /api/v1/tenant` (işletme adı, WhatsApp telefonu, IBAN güncelleme)
- `GET /api/v1/dashboard/today`
- `GET /api/v1/properties`, `PATCH /api/v1/properties/{id}`
- `GET /api/v1/reservations?from=&to=&status=&propertyId=&q=`
- `POST /api/v1/reservations/{id}/release-hold` (`HOLD -> EXPIRED` manuel serbest bırakma; aktif `PENDING`/`UNKNOWN` ödeme varsa `409`)
- `GET /api/v1/ledger/entries?limit=50` (+ `GET /api/v1/ledger/trial-balance` tenant bazlı)
- `GET /api/v1/reconciliation/runs`
- `GET /api/v1/owners`, `POST /api/v1/owners`, `DELETE /api/v1/owners/{ownerId}/properties/{propertyId}`
- `GET /api/v1/owner/overview?month=YYYY-MM&propertyId=`
- `GET /api/v1/public/properties/{slug}`, `POST /api/v1/public/properties/{slug}/holds`, `GET /api/v1/public/reservations/{publicToken}`

### Yerel Demo Seed (`villagov.seed.enabled=true`)
Docker Compose ortamında veritabanı boşsa otomatik olarak 2 ayrı işletme (Sapanca Göl Konaklama + Kırkpınar Bungalov), 4 gerçekçi villa, örnek `HOLD`/`CONFIRMED`/`PAID_IN_FULL` rezervasyonlar ve 1 atanmış `OWNER` hesabı oluşturur. Test profilinde (`villagov.seed.enabled=false`) kapalıdır.

---

## 7. Depo Yapısı, Docker ve CI

- Mevcut depo kökünde Spring Boot projesi (`pom.xml`, `src/`) kalır; Next.js uygulaması `frontend/` alt klasörüne kurulur.
- `docker-compose.yml` içine `web` servisi (`frontend/Dockerfile`, port `3000`, `API_INTERNAL_URL=http://app:8080`) eklenir. Tek komut `docker compose up --build` ile hem backend (`:8080`) hem frontend (`:3000`) ayağa kalkar.
- `.github/workflows/ci.yml` içine `frontend` işi (`npm ci`, `npm run lint`, `npm run typecheck`, `npm run build`) eklenir.
- Yeni backend entegrasyon testi (`MultiTenantAndPublicFlowIntegrationTest`): Tenant A kullanıcısının Tenant B'nin villa/rezervasyon/defterini göremediğini, `OWNER` rolünün yalnızca atanan villayı salt-okunur görüp yazma yapamadığını (`403`), ve `/api/v1/public/**` akışının GiST çakışma korumasını çalıştırdığını doğrular.

---

## 8. Builder'a Bırakılan Detaylar

- Next.js klasör içi bileşen hiyerarşisi, `lucide-react` ikon seçimleri, Tailwind v4 / CSS custom property düzeni ve PWA `manifest.webmanifest` ikon üretimi (SVG/PNG).
- Takvim bileşeninin kendi hafif React implementasyonu (ağır harici takvim kütüphanesi yerine `date-fns` + CSS Grid ile tam Türkçe ve yarım-açık `[checkIn, checkOut)` desteği).
- Mock Bank test modu seçicisinin UI'da "Gelişmiş / Simülasyon" açılır bölümü içinde konumlandırılması.
