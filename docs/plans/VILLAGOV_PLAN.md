# Villagov v2 uygulama planı: elle ödeme, çoklu işletme, taşıma, takvim

Temel commit: `83821b8`. Bu plan önceki tüm planların yerine geçer. Çelişki olursa bu dosya geçerlidir.

## 0. Çalışma kuralları

1. `git pull` yap, `feature/v2-calendar` dalını aç. `main`'e doğrudan yazma.
2. Sıra: **Aşama 1 → 2 → 3**. Her aşamanın sonunda testleri çalıştır (`./mvnw -B verify`, Windows'ta `.\mvnw.cmd -B verify`; wrapper yoksa `mvn`). Docker açık olmalı. Yeşil değilse sonraki aşamaya geçme.
3. Her aşama sonunda dur; değişen dosyaları, test çıktısını ve değiştirdiğin eski testleri gerekçesiyle raporla, onay bekle.
4. `V1`–`V4` migration dosyalarına dokunma.
5. Eski testlerden yalnızca **kaldırılan davranışı** (otomatik kapora, sabit tutar, tek kapora/tek kalan, eski defter kayıt adları) sınayanları değiştir. Başka hiçbir kontrolü silme veya gevşetme.
6. Plan ile kod çelişirse tahmin yürütme, dur ve sor.

## 1. Kesinleşmiş iş kuralları

- Sistem kapora hesaplamaz. İşletmeci ne kadar aldıysa onu girer; sınırsız sayıda ara ödeme olabilir (IBAN, POS, nakit).
- Ekranda: **Toplam · Alınan Kapora · Kalan**. "Alınan Kapora" = o ana kadar alınan net para.
- İlk ödeme `HOLD → CONFIRMED`. Kalan sıfır olunca `PAID_IN_FULL`. Tek seferde tam ödeme doğrudan `PAID_IN_FULL`.
- Toplam tutarı yalnızca işletmeci değiştirir.
- HOLD süresi: işletmeci 180 dk, herkese açık sayfa 15 dk (ikisi de ayarlanabilir).
- İptal: girişe 7 gün ve fazlası varsa kesinti 0. Daha azsa önerilen kesinti = `min(ilk ödeme, toplam × iptal oranı) × 0,50`. İşletmeci iade tutarını değiştirebilir.
- Bir hesabın (tenant) birden fazla **işletmesi** olabilir; her villa/bungalov tek bir işletmeye bağlıdır.
- Taşıma yalnızca aynı işletme içinde, aynı tarihlerle yapılır.

---

## Aşama 1: Elle ödeme, toplam değiştirme, iptal

### 1.1 `V5__flexible_payments.sql`

- `reservations.deposit_amount_try`: yalnızca `DROP NOT NULL`. CHECK kısıtına dokunma (NULL değer CHECK'ten geçer). Yeni kayıtlarda NULL kalır.
- `reservations.cancel_deposit_ratio NUMERIC(4,2) NOT NULL DEFAULT 0.30` ekle; mevcut satırları villanın `deposit_ratio` değeriyle doldur. Yeni rezervasyon bu değeri o anki villadan kopyalar. Taşıma bunu değiştirmez.
- `payment_intents.kind` CHECK: `PAYMENT, DEPOSIT, REMAINDER, REFUND`.
- `uq_payment_intents_active_deposit` ve `uq_payment_intents_active_remainder` indekslerini kaldır.
- Yeni: `UNIQUE (reservation_id) WHERE kind <> 'REFUND' AND status IN ('PENDING','UNKNOWN')`.

### 1.2 `PAYMENT` türü her yerde

`grep -rn "DEPOSIT\|REMAINDER\|depositAmount" src k6` çalıştır ve her sonucu tek tek ele al. Özellikle:

- `PaymentService.finalizeSuccessfulBankPayment`: süresi dolmuş/iptal edilmiş rezervasyona geç gelen para için otomatik iade, `kind != REFUND` olan **her** ödemede çalışmalı.
- `ReservationRepository.expireOverdueHolds` ve `PaymentIntentRepository.claimStalePendingPayments`: `kind <> 'REFUND'`.
- `ReservationService.createHold`: `RESERVATION_HOLD_CREATED` olayındaki `depositAmountTry` alanını kaldır. `Map.of` null değer alırsa `NullPointerException` atar.

### 1.3 Rezervasyon oluşturma

- `CreateHoldRequest`: opsiyonel `totalAmountTry` (`@DecimalMin("1.00")`, `@Digits(integer=10, fraction=2)`). Boşsa gecelik fiyat × gece.
- `PublicCreateHoldRequest` tutar almaz.
- `villagov.hold-ttl.operator-minutes=180`, `villagov.hold-ttl.public-minutes=15`; `application.yml`, iki compose dosyası ve `.env.example`.
- `ReservationResponse` ve `PublicReservationView`: `depositAmountTry` yerine `totalAmountTry`, `paidAmountTry`, `remainingAmountTry`. `paid` = başarılı ödemeler eksi başarılı iadeler. Liste sorgusunda N+1 yapma, tek sorguda topla.

### 1.4 Ödeme ekleme: `POST /api/v1/reservations/{id}/payments`

- Gövde: `method`, `amountTry` (zorunlu, > 0, en fazla 2 ondalık). `kind` opsiyonel; `REFUND` gelirse 422, diğer her durumda `PAYMENT` kaydedilir. Idempotency hash'i yöntem ve tutarı içerir.
- `reservations` satırını `FOR UPDATE` ile kilitle. Kilit altında sırayla:
  1. Durum `HOLD` veya `CONFIRMED` olmalı; süresi geçmiş HOLD → 409 `HOLD_EXPIRED`.
  2. Bekleyen (`PENDING`/`UNKNOWN`) ödeme varsa → 409 `PAYMENT_IN_FLIGHT`. **Nakit için de geçerli.**
  3. `amount > total - paid` → 422 `PAYMENT_EXCEEDS_REMAINING`.

### 1.5 Muhasebe (tek kural)

- **Her başarılı ödeme:** `PAYMENT_RECEIPT`, referans = ödeme id. Borç `BANK_CLEARING`/`CASH_ON_HAND`, alacak `DEPOSIT_LIABILITY`.
- **Kalan sıfırlanınca, aynı transaction içinde:** `REVENUE_RECOGNITION`, referans = rezervasyon id. Borç `DEPOSIT_LIABILITY` (toplam), alacak `BOOKING_REVENUE` (toplam). Acente komisyonu da burada tahakkuk eder.
- `hasRemainderRevenuePosted` adını `hasRevenueRecognized` yap. Hem yeni `REVENUE_RECOGNITION` hem eski `REMAINDER_PAYMENT` kayıtlarını tanımalı (eski veriler için).

Böylece tek seferde ödeme, parçalı ödeme ve indirimle kapanan rezervasyon aynı yoldan geçer.

### 1.6 Toplamı değiştirme: `PATCH /api/v1/reservations/{id}/total`

- Yalnızca `OPERATOR`; durum `HOLD` veya `CONFIRMED`; bekleyen ödeme yok; satır kilitli.
- `newTotal < paid` → 422. `PAID_IN_FULL` → 409.
- `newTotal == paid` ve `paid > 0` → `PAID_IN_FULL`, 1.5'teki gelir kaydı.
- `RESERVATION_TOTAL_CHANGED` olayına eski ve yeni tutarı yaz.

### 1.7 İptal

- `GET /{id}/cancel-preview`: `paidTry`, `suggestedRetainedTry`, `suggestedRefundTry`, `daysBeforeCheckIn`.
- `POST /{id}/cancel` gövdesi (opsiyonel): `refundAmountTry` (0 ≤ x ≤ paid, değilse 422) ve `expectedPaidTry` (güncel tutardan farklıysa 409 `PAID_AMOUNT_CHANGED`). İkisi de idempotency hash'ine girer. Arayüz ikisini de gönderir.
- "İlk ödeme" = en erken `settled_at` tarihli başarılı, iade olmayan ödeme. İptal oranı = `cancel_deposit_ratio`. Yuvarlama `HALF_UP`, 2 ondalık.
- İade, ödemelere sondan başa dağıtılır; aynı yöntemdeki parçalar tek iade ayağında birleşir. Nakit hemen, IBAN/POS `PENDING` olarak işlenir.
- `CONFIRMED` iptalinde kesinti `DEPOSIT_LIABILITY → BOOKING_REVENUE`; `PAID_IN_FULL` iadesi `BOOKING_REVENUE`'dan düşer. Mevcut komisyon ters kaydı kalır.
- Mevcut koşullar korunur: giriş günü ve sonrasında iptal yok, bekleyen ödemede iptal yok.
- Herkese açık sayfadaki iptal metni sabit olmaktan çıkar ve bu kuralı villanın oranıyla anlatır.

### 1.8 Aşama 1 testleri (`FlexiblePaymentIntegrationTest`)

- 3.000 IBAN + 5.000 nakit + 12.000 POS: durumlar, defter kayıtları, mizan, `DEPOSIT_LIABILITY = 0`.
- Tek seferde tam ödeme; ardından iptal ve banka iadesi `BOOKING_REVENUE`'dan düşüyor.
- Fazla ödeme 422; aynı anda iki ödeme toplamı aşamıyor; banka ödemesi beklerken nakit 409.
- `TIMEOUT` → worker sonuçlandırıyor; aynı `Idempotency-Key` ikinci kayıt açmıyor.
- Geç gelen `PAYMENT` → otomatik iade sıraya giriyor.
- Toplam değiştirme: artır, azalt, ödenenin altına (422), ödenene eşitle (`PAID_IN_FULL`).
- İptal: 7 gün sınırı (7 ve 6 gün), tek seferde 20.000 ödeme + oran 0,30 → kesinti 3.000; iade 0 ve tam iade; karma yöntem dağıtımı; `PAID_AMOUNT_CHANGED`.
- **Migration testi:** `V4`'e kadar kur, eski kapora/kalan verisi ekle, sonra güncelle; eski `PAID_IN_FULL` kaydın iptali doğru hesaba gidiyor.
- `k6/mixed_booking_flow.js` açık tutar gönderecek şekilde güncellenir.

---

## Aşama 2: İşletmeler, taşıma, boşluk bulucu

### 2.1 `V6__businesses.sql`

- `businesses(id, tenant_id, name, whatsapp_phone, iban_info, account_holder, created_at)`, `UNIQUE(id, tenant_id)`.
- Her tenant için, mevcut bilgilerini kopyalayan bir işletme oluştur.
- `properties.business_id`: ekle, doldur, `NOT NULL`; `(business_id, tenant_id)` birleşik foreign key.
- Kayıt (`register`) artık varsayılan işletmeyi de oluşturur. `DemoDataSeeder` ve testlerde doğrudan SQL ile villa ekleyen yerleri güncelle.

### 2.2 API

- `GET/POST/PATCH /api/v1/businesses` (yazma yalnızca `OPERATOR`, başka tenant → 404). Silme yok.
- Villa oluşturmada opsiyonel `businessId`: hesapta tek işletme varsa otomatik, birden fazlaysa zorunlu (422). Villa güncellemede `businessId` değiştirilebilir.
- Herkese açık sayfa adı, WhatsApp, IBAN ve alıcı adını **villanın işletmesinden** alır.
- Mevcut tenant güncelleme ucu, hesapta tek işletme varsa o işletmeyi de günceller.

### 2.3 Takvim verisi: `GET /api/v1/calendar?from&to&businessId`

İşletmenin aktif villaları ve aralıktaki `HOLD/CONFIRMED/PAID_IN_FULL` rezervasyonları (tutarlarla). En fazla 62 gün; sayfa sınırı yok. Yalnızca `OPERATOR`.

### 2.4 Boş villa bulucu: `GET /api/v1/properties/available?checkIn&checkOut&businessId`

Aralıkta çakışması olmayan aktif villalar: işletme adı, kapasite, gecelik fiyat, önerilen toplam.

### 2.5 Taşıma

- `GET /{id}/move-options`: aynı işletmede, o tarihlerde boş, aktif villalar; her biri için `lowerCapacity` ve `differentOwner` bayrakları.
- `POST /{id}/move` gövde `{targetPropertyId}`, `Idempotency-Key` zorunlu.
- İzin: `HOLD/CONFIRMED/PAID_IN_FULL`, giriş tarihi bugün veya sonrası, bekleyen ödeme yok. Aynı villa → 422, başka işletme → 422, pasif hedef → 409.
- Kilit sırası: iki villanın advisory lock'u (id sırasıyla), sonra rezervasyon satırı `FOR UPDATE`; kilitten sonra kaynak villayı yeniden kontrol et.
- Yalnızca `property_id` değişir. Çakışma (`23P01`) → 409, kayıt yerinde kalır.
- Commit sonrası iki villanın cache'ini temizle, `RESERVATION_MOVED` olayı yaz.
- Sahipler farklıysa gelir yeni villanın sahibine geçer; arayüz onaydan önce bunu söyler.

### 2.6 Testler ve demo

- İşletme izolasyonu; iki işletmede doğru IBAN; migration sonrası her villanın işletmesi var.
- Taşıma: başarılı, çakışma, başka işletme, başka tenant (404), bekleyen ödeme, geri alma, iki eşzamanlı taşıma aynı boşluğa (yalnızca biri başarılı).
- Demo veri (tarihler bugüne göre): 2 işletme, birinde 2 bungalov; bungalov 1'de Pzt–Sal ve Cum–Cmt dolu, bungalov 2'de Çar–Per dolu (taşıma örneği).

---

## Aşama 3: Mobil öncelikli arayüz (`web/`)

Önce `node -v` ile Node kurulu mu kontrol et; değilse dur ve söyle.

### 3.1 Teknik

- Next.js App Router, TypeScript, Tailwind; tamamen Türkçe.
- JWT yalnızca `HttpOnly; Secure (production); SameSite=Lax` cookie'de; tarayıcı depolamasına yazılmaz. API çağrıları Next.js üzerinden geçer; yazma isteklerinde `Origin` kontrol edilir.
- Next.js, istemci IP'sini `X-Forwarded-For` ile iletir ve adresi `VILLAGOV_TRUSTED_PROXIES` içinde olur. Olmazsa herkes tek IP sayılır ve hız sınırına takılır.
- Her form açıldığında bir `Idempotency-Key` üret; tekrar denemede aynısını, içerik değişirse yenisini kullan. Gönderirken düğmeyi kilitle.
- Tarihler `Europe/Istanbul` takvim günü olarak işlenir; `toISOString()` ile gün türetme.
- Güncel Next.js sürümünün dosya adlarını kullan (16'da `middleware.ts` yerine `proxy.ts`).

### 3.2 Tasarım

- Ölçü 375 px; masaüstünde de düzgün.
- Renk ve yazı için `docs/design/2026-12-30-villagov-ui-and-multitenant-design.md`.
- Gradyan, emoji, cam efekti, KPI kartı yok.
- Boş = beyaz, `HOLD` = sarı, `CONFIRMED` ve `PAID_IN_FULL` = kırmızı. Renk tek işaret olmasın: hücrede kısa ad ve durum işareti de bulunsun.
- Çıkış günü yarım boyalı; aynı gün yeni giriş varsa sağ yarı onun rengi.
- Dokunma alanı en az 44 px.

### 3.3 Ekranlar

1. **Giriş.**
2. **Üst çubuk:** işletme seçici, "İşletme ekle", zaman çizelgesi / aylık takvim geçişi, "Boş villa bul", çıkış.
3. **Zaman çizelgesi (ana ekran):** satır = villa, sütun = gün, villa adı sütunu sabit.
4. **Aylık takvim:** tek villa, 7 sütun.
5. **İşletme ve villa ekleme/düzenleme** formları.
6. **Boş güne dokunma:** alt panelde misafir, telefon, kanal, giriş–çıkış, toplam (öneri dolu, değiştirilebilir).
7. **Dolu güne dokunma:** misafir, telefon, tarihler, büyük **Toplam · Alınan Kapora · Kalan**, ödeme geçmişi, "Ödeme ekle", "Kalanın tamamı", "Toplamı düzenle", "Taşı", "İptal et". `HOLD` için "Bırak" ve kalan süre.
8. **Taşıma:** "Taşı" → uygun satırlar yeşil çerçeveli, diğerleri soluk → dokun → onay (kapasite ve sahip uyarılarıyla) → 10 sn "Geri al". Sürükle-bırak yok.

Her ekranda yükleniyor, boş ve hata durumları olsun. API hata kodlarını anlaşılır Türkçe cümleye çevir. `UNKNOWN` ödemeyi "Banka onayı bekleniyor" diye göster, ödeme düğmesini kapat.

### 3.4 Kontrol

- `npm run build`, tip kontrolü, lint.
- 375 px'te tüm akışları gerçek backend ile dene ve ekran görüntüsü paylaş.
- CI'a `web` build adımını ekle; README'yi yeni ödeme, iptal ve işletme kurallarına göre güncelle.

## Bu sürümde yok

Misafir sayfası arayüzü, mülk sahibi arayüzü, gerçek ödeme altyapısı, rezervasyon tarihi değiştirme, sürükle-bırak.
