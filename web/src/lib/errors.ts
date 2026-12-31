const ERROR_MAP: Record<string, string> = {
  INVALID_CREDENTIALS: "E-posta veya şifre hatalı.",
  AMBIGUOUS_PHONE_LOGIN: "Bu telefon numarası birden fazla hesapta kayıtlı. Lütfen e-posta adresinizle giriş yapın.",
  AUTHENTICATION_REQUIRED: "Oturumunuz sona erdi. Lütfen tekrar giriş yapın.",
  TOKEN_REVOKED: "Oturumunuz kapatıldı. Lütfen tekrar giriş yapın.",
  INVALID_TOKEN: "Geçersiz oturum. Lütfen tekrar giriş yapın.",
  OPERATOR_ONLY: "Bu ekran yalnızca işletmeci hesapları içindir.",
  RATE_LIMIT_EXCEEDED: "Çok fazla deneme yapıldı. Lütfen biraz bekleyin.",
  DATE_RANGE_UNAVAILABLE: "Seçilen tarihlerde başka bir rezervasyon var.",
  CHECKIN_DATE_IN_PAST: "Giriş tarihi bugünden önce olamaz.",
  INVALID_STAY_PERIOD: "Konaklama süresi en az 1, en fazla 60 gece olmalıdır.",
  INVALID_DATE_RANGE: "Geçerli bir tarih aralığı seçin (en fazla 62 gün).",
  HOLD_EXPIRED: "Bu ön rezervasyonun süresi dolmuş.",
  PAYMENT_IN_FLIGHT: "Sonuçlanmamış bir ödeme kaydı var; işlem tamamlanmadan değişiklik yapılamaz.",
  PAYMENT_EXCEEDS_REMAINING: "Girilen tutar kalan bakiyeden büyük olamaz.",
  PAYMENT_DECLINED: "Ödeme banka tarafından reddedildi.",
  ALREADY_PAID_IN_FULL: "Bu rezervasyonun ödemesi zaten tamamlanmış.",
  TOTAL_BELOW_PAID_AMOUNT: "Yeni toplam tutar, şimdiye kadar alınan paradan düşük olamaz.",
  INVALID_REFUND_AMOUNT: "İade tutarı 0 ile alınan toplam ödeme arasında olmalıdır.",
  PAID_AMOUNT_CHANGED: "Ödenen tutar bu sırada değişti. Ekran yenilendi, lütfen tekrar kontrol edin.",
  CANCELLATION_AFTER_CHECKIN_NOT_ALLOWED: "Giriş günü ve sonrasında iptal işlemi yapılamaz.",
  CANCELLATION_NOT_ALLOWED: "Yalnızca ödemesi alınmış rezervasyonlar iptal edilebilir.",
  HOLD_RELEASE_NOT_ALLOWED: "Yalnızca ön rezervasyonlar serbest bırakılabilir.",
  HOLD_EXTEND_NOT_ALLOWED: "Yalnızca aktif ön rezervasyonların süresi uzatılabilir.",
  HOLD_EXTENSION_LIMIT_REACHED: "Ön rezervasyon süresi şu andan itibaren en fazla 24 saat ileriye uzatılabilir.",
  INVALID_EXTENSION_DURATION: "Uzatma süresi 15 ile 720 dakika arasında olmalıdır.",
  INVALID_REFRESH_TOKEN: "Oturumunuzun süresi doldu. Lütfen tekrar giriş yapın.",
  GOOGLE_AUTH_NOT_CONFIGURED: "Google ile giriş bu sunucuda henüz yapılandırılmamış.",
  INVALID_GOOGLE_TOKEN: "Google hesabı doğrulanamadı. Lütfen tekrar deneyin.",
  OAUTH_ACCOUNT_CONFLICT: "Bu e-posta adresi farklı bir Google hesabına bağlı.",
  MOVE_NOT_ALLOWED: "Bu durumdaki rezervasyon taşınamaz.",
  MOVE_PAST_CHECKIN_NOT_ALLOWED: "Giriş tarihi geçmiş rezervasyon taşınamaz.",
  SAME_PROPERTY: "Rezervasyon zaten bu bungalovda.",
  DIFFERENT_BUSINESS: "Taşıma yalnızca aynı işletmenin bungalovları arasında yapılabilir.",
  PROPERTY_INACTIVE: "Hedef bungalov aktif değil.",
  BUSINESS_ID_REQUIRED: "Lütfen bir işletme seçin.",
  BUSINESS_NOT_FOUND: "İşletme bulunamadı.",
  PROPERTY_NOT_FOUND: "Bungalov bulunamadı.",
  RESERVATION_NOT_FOUND: "Rezervasyon bulunamadı.",
  RESERVATION_STATE_CHANGED: "Kayıt başka bir işlemle güncellendi. Tekrar deneyin.",
  IDEMPOTENCY_IN_PROGRESS: "Aynı işlem şu an işleniyor, lütfen bekleyin.",
  IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_PAYLOAD: "Form içeriği değişti; lütfen tekrar gönderin.",
  INVALID_ORIGIN: "Güvenlik nedeniyle istek reddedildi.",
  BACKEND_UNAVAILABLE: "Sunucuya şu an ulaşılamıyor. Bağlantınızı kontrol edin.",
};

export function translateError(code?: string | null, fallback?: string | null): string {
  if (code && ERROR_MAP[code]) {
    return ERROR_MAP[code];
  }
  if (fallback && fallback.trim().length > 0 && !/^[A-Z0-9_]+$/.test(fallback.trim())) {
    return fallback;
  }
  return "İşlem sırasında bir hata oluştu. Lütfen tekrar deneyin.";
}
