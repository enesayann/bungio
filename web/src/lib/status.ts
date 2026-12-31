import type { PaymentStatus, ReservationStatus } from "@/lib/types";

export interface StatusStyle {
  label: string;
  shortLabel: string;
  bg: string;
  text: string;
  border: string;
  className: string;
  barClassName: string;
}

export const RESERVATION_STATUS_STYLES: Record<ReservationStatus, StatusStyle> = {
  HOLD: {
    label: "Kapora Bekliyor",
    shortLabel: "Kapora Bekliyor",
    bg: "#FEF3C7",
    text: "#92400E",
    border: "#F59E0B",
    className: "bg-[#FEF3C7] text-[#92400E] border border-[#F59E0B]/60",
    barClassName: "bg-[#FEF3C7] text-[#92400E] border border-[#F59E0B]",
  },
  CONFIRMED: {
    label: "Kapora Alındı",
    shortLabel: "Kapora Alındı",
    bg: "#DBEAFE",
    text: "#1E40AF",
    border: "#93C5FD",
    className: "bg-[#DBEAFE] text-[#1E40AF] border border-[#93C5FD]",
    barClassName: "bg-[#DBEAFE] text-[#1E40AF] border border-[#93C5FD]",
  },
  PAID_IN_FULL: {
    label: "Ödeme Tamam",
    shortLabel: "Ödeme Tamam",
    bg: "#DCFCE7",
    text: "#14532D",
    border: "#86EFAC",
    className: "bg-[#DCFCE7] text-[#14532D] border border-[#86EFAC]",
    barClassName: "bg-[#DCFCE7] text-[#14532D] border border-[#86EFAC]",
  },
  EXPIRED: {
    label: "Süre Doldu, Tarih Boşaldı",
    shortLabel: "Süre Doldu",
    bg: "#F5F5F4",
    text: "#57534E",
    border: "#D6D3D1",
    className: "bg-[#F5F5F4] text-[#57534E] border border-[#D6D3D1]",
    barClassName: "bg-[#F5F5F4] text-[#57534E] border border-[#D6D3D1]",
  },
  CANCELLED: {
    label: "İptal Edildi",
    shortLabel: "İptal",
    bg: "#FEF2F2",
    text: "#B91C1C",
    border: "#FECACA",
    className: "bg-[#FEF2F2] text-[#B91C1C] border border-[#FECACA]",
    barClassName: "bg-[#FEF2F2] text-[#B91C1C] border border-[#FECACA]",
  },
};

export const PAYMENT_STATUS_STYLES: Record<PaymentStatus, StatusStyle> = {
  PENDING: {
    label: "İşleniyor",
    shortLabel: "Bekliyor",
    bg: "#EDE9FE",
    text: "#6D28D9",
    border: "#C4B5FD",
    className: "bg-[#EDE9FE] text-[#6D28D9] border border-[#C4B5FD]",
    barClassName: "bg-[#EDE9FE] text-[#6D28D9] border border-[#C4B5FD]",
  },
  UNKNOWN: {
    label: "Banka Sorgulanıyor",
    shortLabel: "Banka Sorgusu",
    bg: "#EDE9FE",
    text: "#6D28D9",
    border: "#C4B5FD",
    className: "bg-[#EDE9FE] text-[#6D28D9] border border-[#C4B5FD]",
    barClassName: "bg-[#EDE9FE] text-[#6D28D9] border border-[#C4B5FD]",
  },
  SUCCEEDED: {
    label: "Alındı",
    shortLabel: "Alındı",
    bg: "#DCFCE7",
    text: "#14532D",
    border: "#86EFAC",
    className: "bg-[#DCFCE7] text-[#14532D] border border-[#86EFAC]",
    barClassName: "bg-[#DCFCE7] text-[#14532D] border border-[#86EFAC]",
  },
  FAILED: {
    label: "Başarısız",
    shortLabel: "Başarısız",
    bg: "#FEF2F2",
    text: "#B91C1C",
    border: "#FECACA",
    className: "bg-[#FEF2F2] text-[#B91C1C] border border-[#FECACA]",
    barClassName: "bg-[#FEF2F2] text-[#B91C1C] border border-[#FECACA]",
  },
};

export function formatReservationCode(publicToken: string): string {
  const clean = publicToken.replace(/[^a-zA-Z0-9]/g, "").toUpperCase();
  return `VG-${clean.slice(0, 8)}`;
}
