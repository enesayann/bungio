import { formatTrRange } from "@/lib/dates";
import { formatTry } from "@/lib/format";
import { formatReservationCode } from "@/lib/status";

/**
 * Normalizes a Turkish or international phone number into digits for wa.me links.
 * Preserves non-Turkish international numbers when prefixed with `+` (e.g. +49 170 1234567 -> 491701234567).
 */
export function normalizeTrPhoneForWa(raw: string | null | undefined): string {
  const trimmed = (raw ?? "").trim();
  const digits = trimmed.replace(/\D/g, "");
  if (!digits) return "";
  if (trimmed.startsWith("+") && !digits.startsWith("90")) {
    return digits.slice(0, 15);
  }
  if (digits.startsWith("90") && digits.length >= 12) return digits.slice(0, 12);
  if (digits.startsWith("0") && digits.length >= 11) return `9${digits.slice(0, 11)}`;
  if (digits.length === 10) return `90${digits}`;
  if (digits.startsWith("90")) return digits;
  return `90${digits}`;
}

/**
 * Formats Turkish numbers as `+90 5XX XXX XX XX` while allowing foreign `+` numbers verbatim
 * (e.g. `+49 170 1234567`, `+44 ...`, `+966 ...`).
 */
export function formatTrPhoneInput(raw: string): string {
  const trimmed = raw.trimStart();
  if (trimmed.startsWith("+")) {
    const afterPlus = trimmed.slice(1).replace(/\D/g, "");
    if (afterPlus.length === 0) return "+";
    if (afterPlus === "9") return "+9";
    if (afterPlus === "90") return "+90";
    // Non-Turkish international numbers (e.g. +971, +966, +49, +44)
    if (!afterPlus.startsWith("90")) {
      const capped = afterPlus.slice(0, 15);
      const chunks = capped.match(/.{1,3}/g) ?? [capped];
      return `+${chunks.join(" ")}`;
    }
    // Turkish number explicitly starting with +90
    let local = afterPlus.slice(2);
    if (local.length > 10 && local.startsWith("0")) local = local.slice(1);
    local = local.slice(0, 10);
    if (!local) return "+90";
    const parts = [
      local.slice(0, 3),
      local.slice(3, 6),
      local.slice(6, 8),
      local.slice(8, 10),
    ].filter(Boolean);
    return `+90 ${parts.join(" ")}`;
  }

  let digits = raw.replace(/\D/g, "");
  if (digits.startsWith("90") && digits.length >= 12) digits = digits.slice(2);
  if (digits.startsWith("0")) digits = digits.slice(1);
  digits = digits.slice(0, 10);

  if (!digits) return "";
  const parts = [
    digits.slice(0, 3),
    digits.slice(3, 6),
    digits.slice(6, 8),
    digits.slice(8, 10),
  ].filter(Boolean);
  return `+90 ${parts.join(" ")}`;
}

export function buildWaMeHref(phone: string | null | undefined, message: string): string {
  const clean = normalizeTrPhoneForWa(phone);
  const encoded = encodeURIComponent(message);
  if (!clean) return `https://wa.me/?text=${encoded}`;
  return `https://wa.me/${clean}?text=${encoded}`;
}

export function buildHoldGuestMessage(params: {
  guestName: string;
  propertyName: string;
  checkIn: string;
  checkOut: string;
  totalAmountTry: number;
  depositAmountTry: number | null;
  holdMinutesLabel: string;
  publicUrl: string;
  publicToken: string;
}): string {
  const code = formatReservationCode(params.publicToken);
  const depositLine =
    params.depositAmountTry && params.depositAmountTry > 0
      ? `\nKapora: ${formatTry(params.depositAmountTry)}`
      : "";
  return [
    `Merhaba ${params.guestName},`,
    `${params.propertyName} için ön rezervasyonunuz oluşturuldu (${code}).`,
    `Tarihler: ${formatTrRange(params.checkIn, params.checkOut)}`,
    `Toplam Tutar: ${formatTry(params.totalAmountTry)}${depositLine}`,
    `Takvim kilidi süresi: ${params.holdMinutesLabel}`,
    `Ödeme bilgileri ve rezervasyon özeti için:\n${params.publicUrl}`,
  ].join("\n");
}

export function buildDepositConfirmedMessage(params: {
  guestName: string;
  propertyName: string;
  checkIn: string;
  checkOut: string;
  paidAmountTry: number;
  remainingAmountTry: number;
  publicUrl: string;
  publicToken: string;
}): string {
  const code = formatReservationCode(params.publicToken);
  const statusLine =
    params.remainingAmountTry <= 0
      ? "Ödemeniz tamamlandı, rezervasyonunuz kesinleşti."
      : `Ödemeniz alındı, rezervasyonunuz onaylandı. Kalan tutar: ${formatTry(params.remainingAmountTry)}`;
  return [
    `Merhaba ${params.guestName},`,
    `${params.propertyName} (${formatTrRange(params.checkIn, params.checkOut)}) — ${code}`,
    `Alınan Ödeme: ${formatTry(params.paidAmountTry)}`,
    statusLine,
    `Rezervasyon detayınız:\n${params.publicUrl}`,
  ].join("\n");
}

export function buildGuestReceiptMessage(params: {
  businessName: string;
  propertyName: string;
  publicToken: string;
  checkIn: string;
  checkOut: string;
}): string {
  const code = formatReservationCode(params.publicToken);
  return `Merhaba ${params.businessName}, ${params.propertyName} (${formatTrRange(
    params.checkIn,
    params.checkOut
  )}) ${code} kodlu rezervasyonum hakkında yazıyorum / dekontumu paylaşıyorum.`;
}

export function buildSingleQuoteMessage(params: {
  propertyName: string;
  maxGuests: number;
  checkIn: string;
  checkOut: string;
  nights: number;
  totalAmountTry: number;
}): string {
  return `Merhaba, ${formatTrRange(params.checkIn, params.checkOut)} (${params.nights} gece) tarihlerinde ${params.propertyName} (${params.maxGuests} kişilik) boş. Toplam ücretimiz ${formatTry(params.totalAmountTry)}. Yer ayırmamızı ister misiniz?`;
}

export function buildMultiQuoteMessage(params: {
  checkIn: string;
  checkOut: string;
  nights: number;
  options: Array<{ name: string; maxGuests: number; suggestedTotalTry: number }>;
}): string {
  const lines = params.options.map(
    (o) => `• ${o.name} (${o.maxGuests} kişilik): ${formatTry(o.suggestedTotalTry)}`
  );
  return [
    `Merhaba, ${formatTrRange(params.checkIn, params.checkOut)} (${params.nights} gece) için boş yerlerimiz:`,
    ...lines,
    "Hangisi için yer ayırmamızı istersiniz?",
  ].join("\n");
}

export function buildHoldReminderMessage(params: {
  guestName: string;
  propertyName: string;
  checkIn: string;
  checkOut: string;
  holdDeadlineTime: string | null;
}): string {
  const deadline = params.holdDeadlineTime
    ? `Saat ${params.holdDeadlineTime}'ye kadar`
    : "Kısa süre içinde";
  return `Merhaba ${params.guestName}, ${params.propertyName} (${formatTrRange(
    params.checkIn,
    params.checkOut
  )}) için ayırdığımız tarihler ${deadline.toLowerCase()} tutuluyor. Devam edecek misiniz?`;
}

export function buildVillaMovedMessage(params: {
  guestName: string;
  oldPropertyName: string;
  newPropertyName: string;
  checkIn: string;
  checkOut: string;
  publicUrl: string;
}): string {
  return [
    `Merhaba ${params.guestName},`,
    `${formatTrRange(params.checkIn, params.checkOut)} tarihli rezervasyonunuz ${params.oldPropertyName} yerine ${params.newPropertyName} olarak güncellendi.`,
    `Güncel detayınız:\n${params.publicUrl}`,
  ].join("\n");
}
