import type { BookingChannel, PaymentMethod, PaymentStatus, ReservationStatus } from "@/lib/types";

const TRY_FORMATTER = new Intl.NumberFormat("tr-TR", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

export function formatTry(value: number | string | null | undefined): string {
  const num = Number(value ?? 0);
  if (!Number.isFinite(num)) return "0,00 ₺";
  return `${TRY_FORMATTER.format(num)} ₺`;
}

export function shortGuestName(fullName: string): string {
  const parts = fullName.trim().split(/\s+/).filter(Boolean);
  if (parts.length === 0) return "Misafir";
  if (parts.length === 1) return parts[0].slice(0, 10);
  return `${parts[0]} ${parts[1][0].toLocaleUpperCase("tr-TR")}.`;
}

export function formatHoldCountdown(expiresAtIso: string | null, nowMs: number): string {
  if (!expiresAtIso) return "—";
  const diffSec = Math.max(0, Math.floor((new Date(expiresAtIso).getTime() - nowMs) / 1000));
  if (diffSec === 0) return "Süresi doldu";
  const hours = Math.floor(diffSec / 3600);
  const minutes = Math.floor((diffSec % 3600) / 60);
  const seconds = diffSec % 60;
  if (hours > 0) {
    return `${hours} sa ${String(minutes).padStart(2, "0")} dk`;
  }
  return `${String(minutes).padStart(2, "0")}:${String(seconds).padStart(2, "0")}`;
}

export function statusLabelTr(status: ReservationStatus): string {
  switch (status) {
    case "HOLD":
      return "Ön Rezervasyon";
    case "CONFIRMED":
      return "Kısmi Ödeme";
    case "PAID_IN_FULL":
      return "Tam Ödendi";
    case "CANCELLED":
      return "İptal";
    case "EXPIRED":
      return "Süresi Doldu";
  }
}

export function statusMarkerTr(status: ReservationStatus): string {
  switch (status) {
    case "HOLD":
      return "Ops";
    case "CONFIRMED":
      return "Kısmi";
    case "PAID_IN_FULL":
      return "Tam";
    default:
      return "";
  }
}

export function channelLabelTr(channel: BookingChannel): string {
  switch (channel) {
    case "WHATSAPP":
      return "WhatsApp";
    case "INSTAGRAM":
      return "Instagram";
    case "WEB":
      return "Web";
    case "PHONE":
      return "Telefon";
    case "AGENCY":
      return "Acente";
  }
}

export function channelShortTr(channel: BookingChannel): string {
  switch (channel) {
    case "WHATSAPP":
      return "WA";
    case "INSTAGRAM":
      return "IG";
    case "WEB":
      return "Web";
    case "PHONE":
      return "Tel";
    case "AGENCY":
      return "Ac";
  }
}

export function methodLabelTr(method: PaymentMethod): string {
  switch (method) {
    case "IBAN":
      return "IBAN / Havale";
    case "POS":
      return "POS / Kart";
    case "CASH":
      return "Nakit";
  }
}

export function paymentStatusLabelTr(status: PaymentStatus): string {
  switch (status) {
    case "SUCCEEDED":
      return "Alındı";
    case "PENDING":
      return "İşleniyor";
    case "UNKNOWN":
      return "Banka onayı bekleniyor";
    case "FAILED":
      return "Başarısız";
  }
}
