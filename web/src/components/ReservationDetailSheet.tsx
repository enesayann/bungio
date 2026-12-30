"use client";

import { useEffect, useState } from "react";
import { AlertCircle, ArrowRightLeft, Clock, Phone, Trash2, X } from "lucide-react";
import { BottomSheet } from "@/components/BottomSheet";
import { ApiClientError, apiRequest, useStableIdempotencyKey } from "@/lib/api";
import { formatDateRangeTr, todayIstanbul } from "@/lib/dates";
import {
  channelLabelTr,
  formatHoldCountdown,
  formatTry,
  methodLabelTr,
  paymentStatusLabelTr,
  statusLabelTr,
} from "@/lib/format";
import type {
  CancelPreviewResponse,
  CancelReservationResponse,
  PaymentMethod,
  Property,
  Reservation,
  ReservationDetail,
} from "@/lib/types";

interface ReservationDetailSheetProps {
  open: boolean;
  reservation: Reservation | null;
  property: Property | null;
  variant?: "sheet" | "docked";
  onClose: () => void;
  onChanged: (message?: string) => Promise<void>;
  onStartMove: (reservation: Reservation) => Promise<void>;
}

const METHODS: Array<{ value: PaymentMethod; label: string }> = [
  { value: "IBAN", label: "IBAN" },
  { value: "POS", label: "POS" },
  { value: "CASH", label: "Nakit" },
];

export function ReservationDetailSheet({
  open,
  reservation,
  property,
  variant = "sheet",
  onClose,
  onChanged,
  onStartMove,
}: ReservationDetailSheetProps) {
  const [detail, setDetail] = useState<ReservationDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [nowMs, setNowMs] = useState(() => Date.now());

  const [panel, setPanel] = useState<"none" | "pay" | "total" | "cancel">("none");
  const [payAmount, setPayAmount] = useState("");
  const [payMethod, setPayMethod] = useState<PaymentMethod>("IBAN");
  const [newTotal, setNewTotal] = useState("");
  const [cancelPreview, setCancelPreview] = useState<CancelPreviewResponse | null>(null);
  const [refundOverride, setRefundOverride] = useState("");

  const payIdem = useStableIdempotencyKey("pay");
  const cancelIdem = useStableIdempotencyKey("cancel");

  useEffect(() => {
    if (!open || !reservation) return;
    let active = true;
    apiRequest<ReservationDetail>(`/api/proxy/reservations/${reservation.id}`)
      .then((d) => {
        if (!active) return;
        setDetail(d);
        setError(null);
        setPayAmount(d.reservation.remainingAmountTry > 0 ? d.reservation.remainingAmountTry.toFixed(2) : "");
        setNewTotal(d.reservation.totalAmountTry.toFixed(2));
      })
      .catch((err) => {
        if (!active) return;
        setError(err instanceof ApiClientError ? err.message : "Detay yüklenemedi.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [open, reservation]);

  useEffect(() => {
    if (!open || detail?.reservation.status !== "HOLD") return;
    const timer = setInterval(() => setNowMs(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [open, detail?.reservation.status]);

  const current = detail?.reservation ?? reservation;
  const payments = detail?.payments ?? [];
  const hasUnknownPayment = payments.some((p) => p.kind !== "REFUND" && (p.status === "UNKNOWN" || p.status === "PENDING"));
  const today = todayIstanbul();
  const canPay =
    current &&
    (current.status === "HOLD" || current.status === "CONFIRMED") &&
    current.remainingAmountTry > 0 &&
    !hasUnknownPayment;
  const canMove =
    current &&
    (current.status === "HOLD" || current.status === "CONFIRMED" || current.status === "PAID_IN_FULL") &&
    current.checkIn >= today &&
    !hasUnknownPayment;
  const canCancel =
    current &&
    (current.status === "CONFIRMED" || current.status === "PAID_IN_FULL") &&
    current.checkIn > today &&
    !hasUnknownPayment;

  async function refreshDetail(id: string) {
    const fresh = await apiRequest<ReservationDetail>(`/api/proxy/reservations/${id}`);
    setDetail(fresh);
    setPayAmount(fresh.reservation.remainingAmountTry > 0 ? fresh.reservation.remainingAmountTry.toFixed(2) : "");
    setNewTotal(fresh.reservation.totalAmountTry.toFixed(2));
  }

  async function submitPayment(amountNumber: number, method: PaymentMethod) {
    if (!current || busy) return;
    setError(null);
    if (!Number.isFinite(amountNumber) || amountNumber <= 0) {
      setError("Lütfen 0'dan büyük bir tutar girin.");
      return;
    }
    const payload = {
      method,
      amountTry: Number(amountNumber.toFixed(2)),
    };
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/payments`, {
        method: "POST",
        body: payload,
        idempotencyKey: payIdem.getKey({ resId: current.id, ...payload }),
      });
      payIdem.reset();
      await refreshDetail(current.id);
      setPanel("none");
      await onChanged("Ödeme kaydedildi.");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Ödeme kaydedilemedi.");
      await refreshDetail(current.id).catch(() => {});
    } finally {
      setBusy(false);
    }
  }

  async function handleUpdateTotal(e: React.FormEvent) {
    e.preventDefault();
    if (!current || busy) return;
    setError(null);
    const parsed = Number(newTotal.replace(",", "."));
    if (!Number.isFinite(parsed) || parsed < 1) {
      setError("Lütfen geçerli bir toplam tutar girin.");
      return;
    }
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/total`, {
        method: "PATCH",
        body: { totalAmountTry: Number(parsed.toFixed(2)) },
      });
      await refreshDetail(current.id);
      setPanel("none");
      await onChanged("Toplam tutar güncellendi.");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Toplam güncellenemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function handleReleaseHold() {
    if (!current || busy) return;
    setError(null);
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/release-hold`, {
        method: "POST",
      });
      await onChanged("Ön rezervasyon bırakıldı.");
      onClose();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "İşlem başarısız.");
    } finally {
      setBusy(false);
    }
  }

  async function openCancelPanel() {
    if (!current || busy) return;
    setError(null);
    setBusy(true);
    try {
      const preview = await apiRequest<CancelPreviewResponse>(
        `/api/proxy/reservations/${current.id}/cancel-preview`
      );
      setCancelPreview(preview);
      setRefundOverride(preview.suggestedRefundTry.toFixed(2));
      setPanel("cancel");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "İptal önizlemesi alınamadı.");
    } finally {
      setBusy(false);
    }
  }

  async function handleConfirmCancel(e: React.FormEvent) {
    e.preventDefault();
    if (!current || !cancelPreview || busy) return;
    setError(null);
    const parsedRefund = Number(refundOverride.replace(",", "."));
    if (!Number.isFinite(parsedRefund) || parsedRefund < 0 || parsedRefund > cancelPreview.paidTry) {
      setError(`İade tutarı 0,00 ile ${formatTry(cancelPreview.paidTry)} arasında olmalıdır.`);
      return;
    }
    const payload = {
      refundAmountTry: Number(parsedRefund.toFixed(2)),
      expectedPaidTry: cancelPreview.paidTry,
    };
    setBusy(true);
    try {
      await apiRequest<CancelReservationResponse>(`/api/proxy/reservations/${current.id}/cancel`, {
        method: "POST",
        body: payload,
        idempotencyKey: cancelIdem.getKey({ resId: current.id, ...payload }),
      });
      cancelIdem.reset();
      await onChanged("Rezervasyon iptal edildi.");
      onClose();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "İptal tamamlanamadı.");
      if (err instanceof ApiClientError && err.code === "PAID_AMOUNT_CHANGED") {
        await refreshDetail(current.id).catch(() => {});
        setPanel("none");
      }
    } finally {
      setBusy(false);
    }
  }

  const contentBody = loading && !detail ? (
        <div className="py-8 text-center text-sm text-[#57534e]">Yükleniyor...</div>
      ) : current ? (
        <div className="space-y-4">
          {/* Status + Contact */}
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
            <span
              className={`px-2 py-1 rounded-sm font-bold ${
                current.status === "HOLD"
                  ? "bg-[#fef08a] text-[#713f12]"
                  : current.status === "PAID_IN_FULL"
                    ? "bg-[#14532d] text-white"
                    : current.status === "CONFIRMED"
                      ? "bg-[#dc2626] text-white"
                      : "bg-[#f5f5f4] text-[#57534e]"
              }`}
            >
              {statusLabelTr(current.status)}
            </span>

            <span className="text-[#57534e]">{channelLabelTr(current.channel)}</span>

            <a
              href={`tel:${current.guestPhone}`}
              className="inline-flex items-center gap-1 text-[#14532d] font-mono tabular-nums font-semibold"
            >
              <Phone size={13} />
              {current.guestPhone}
            </a>
          </div>

          {/* HOLD countdown + Release */}
          {current.status === "HOLD" && (
            <div className="flex items-center justify-between gap-2 rounded-md border border-[#ca8a04] bg-[#fef9c3] px-3 py-2">
              <div className="flex items-center gap-1.5 text-xs font-semibold text-[#713f12]">
                <Clock size={14} />
                <span className="font-mono tabular-nums">
                  Kalan süre: {formatHoldCountdown(current.holdExpiresAt, nowMs)}
                </span>
              </div>
              <button
                type="button"
                disabled={busy || hasUnknownPayment}
                onClick={handleReleaseHold}
                className="min-h-[44px] px-3 rounded-md border border-[#713f12] bg-white text-[#713f12] text-xs font-bold disabled:opacity-50"
              >
                Bırak
              </button>
            </div>
          )}

          {/* UNKNOWN payment lock banner */}
          {hasUnknownPayment && (
            <div className="flex items-start gap-2 rounded-md border border-indigo-400 bg-indigo-50 px-3 py-2.5 text-xs text-indigo-900">
              <AlertCircle size={16} className="shrink-0 mt-0.5" />
              <div>
                <strong>Banka onayı bekleniyor.</strong> Bekleyen işlem sonuçlanmadan yeni ödeme, toplam
                değişikliği, taşıma veya iptal yapılamaz.
              </div>
            </div>
          )}

          {/* Large 3-number money summary */}
          <div className="grid grid-cols-3 gap-1.5">
            <div className="rounded-md border border-[#e7e5e4] bg-[#fafaf9] px-1.5 py-2.5 text-center">
              <div className="text-[11px] font-medium text-[#57534e]">Toplam</div>
              <div className="text-[13px] sm:text-base font-bold font-mono tabular-nums text-[#1c1917] mt-0.5 leading-tight whitespace-nowrap">
                {formatTry(current.totalAmountTry)}
              </div>
            </div>
            <div className="rounded-md border border-[#e7e5e4] bg-[#f0fdf4] px-1.5 py-2.5 text-center">
              <div className="text-[11px] font-medium text-[#14532d]">Alınan Kapora</div>
              <div className="text-[13px] sm:text-base font-bold font-mono tabular-nums text-[#14532d] mt-0.5 leading-tight whitespace-nowrap">
                {formatTry(current.paidAmountTry)}
              </div>
            </div>
            <div className="rounded-md border border-[#e7e5e4] bg-[#fef2f2] px-1.5 py-2.5 text-center">
              <div className="text-[11px] font-medium text-[#991b1b]">Kalan</div>
              <div className="text-[13px] sm:text-base font-bold font-mono tabular-nums text-[#b91c1c] mt-0.5 leading-tight whitespace-nowrap">
                {formatTry(current.remainingAmountTry)}
              </div>
            </div>
          </div>

          {current.notes && (
            <div className="text-xs text-[#57534e] bg-[#f5f5f4] rounded-md px-3 py-2">
              <span className="font-semibold text-[#1c1917]">Not: </span>
              {current.notes}
            </div>
          )}

          {/* Primary action buttons */}
          <div className="grid grid-cols-2 gap-2">
            <button
              type="button"
              disabled={!canPay || busy}
              onClick={() => {
                setError(null);
                setPayAmount(current.remainingAmountTry.toFixed(2));
                setPanel(panel === "pay" ? "none" : "pay");
              }}
              className="min-h-[46px] rounded-md bg-[#14532d] hover:bg-[#166534] disabled:opacity-45 text-white text-sm font-semibold"
            >
              Ödeme ekle
            </button>

            <button
              type="button"
              disabled={!canPay || busy}
              onClick={() => submitPayment(current.remainingAmountTry, payMethod)}
              className="min-h-[46px] rounded-md border border-[#14532d] bg-white hover:bg-[#f0fdf4] disabled:opacity-45 text-[#14532d] text-sm font-semibold"
            >
              Kalanın tamamı
            </button>
          </div>

          {/* Inline Add Payment Panel */}
          {panel === "pay" && canPay && (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                submitPayment(Number(payAmount.replace(",", ".")), payMethod);
              }}
              className="rounded-md border border-[#d6d3d1] bg-[#fafaf9] p-3 space-y-3"
            >
              <div className="grid grid-cols-2 gap-2">
                <div>
                  <label htmlFor="pay-amount" className="block text-xs font-semibold mb-1">
                    Tutar (₺)
                  </label>
                  <input
                    id="pay-amount"
                    type="number"
                    step="0.01"
                    min="0.01"
                    max={current.remainingAmountTry}
                    required
                    value={payAmount}
                    onChange={(e) => setPayAmount(e.target.value)}
                    className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-sm font-mono font-bold tabular-nums"
                  />
                </div>
                <div>
                  <label htmlFor="pay-method" className="block text-xs font-semibold mb-1">
                    Yöntem
                  </label>
                  <select
                    id="pay-method"
                    value={payMethod}
                    onChange={(e) => setPayMethod(e.target.value as PaymentMethod)}
                    className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-sm"
                  >
                    {METHODS.map((m) => (
                      <option key={m.value} value={m.value}>
                        {m.label}
                      </option>
                    ))}
                  </select>
                </div>
              </div>
              <button
                type="submit"
                disabled={busy}
                className="w-full min-h-[44px] rounded-md bg-[#14532d] text-white text-sm font-semibold disabled:opacity-60"
              >
                {busy ? "Kaydediliyor..." : "Ödemeyi Kaydet"}
              </button>
            </form>
          )}

          {/* Secondary actions: Edit Total / Move / Cancel */}
          <div className="grid grid-cols-3 gap-2">
            <button
              type="button"
              disabled={
                busy ||
                hasUnknownPayment ||
                (current.status !== "HOLD" && current.status !== "CONFIRMED")
              }
              onClick={() => {
                setError(null);
                setNewTotal(current.totalAmountTry.toFixed(2));
                setPanel(panel === "total" ? "none" : "total");
              }}
              className="min-h-[44px] rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4] disabled:opacity-40 text-xs font-semibold text-[#1c1917] px-2"
            >
              Toplamı düzenle
            </button>

            <button
              type="button"
              disabled={!canMove || busy}
              onClick={() => onStartMove(current)}
              className="min-h-[44px] rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4] disabled:opacity-40 text-xs font-semibold text-[#1c1917] px-2 flex items-center justify-center gap-1"
            >
              <ArrowRightLeft size={13} />
              <span>Taşı</span>
            </button>

            <button
              type="button"
              disabled={!canCancel || busy}
              onClick={openCancelPanel}
              className="min-h-[44px] rounded-md border border-red-300 bg-white hover:bg-red-50 disabled:opacity-40 text-xs font-semibold text-red-700 px-2 flex items-center justify-center gap-1"
            >
              <Trash2 size={13} />
              <span>İptal et</span>
            </button>
          </div>

          {/* Inline Edit Total Panel */}
          {panel === "total" && (
            <form
              onSubmit={handleUpdateTotal}
              className="rounded-md border border-[#d6d3d1] bg-[#fafaf9] p-3 space-y-2.5"
            >
              <label htmlFor="edit-total" className="block text-xs font-semibold">
                Yeni Toplam Tutar (en az {formatTry(current.paidAmountTry)})
              </label>
              <input
                id="edit-total"
                type="number"
                step="0.01"
                min={Math.max(1, current.paidAmountTry)}
                required
                value={newTotal}
                onChange={(e) => setNewTotal(e.target.value)}
                className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-3 text-sm font-mono font-bold tabular-nums"
              />
              <button
                type="submit"
                disabled={busy}
                className="w-full min-h-[44px] rounded-md bg-[#1c1917] text-white text-sm font-semibold disabled:opacity-60"
              >
                {busy ? "Güncelleniyor..." : "Toplamı Kaydet"}
              </button>
            </form>
          )}

          {/* Inline Cancel Confirmation Panel */}
          {panel === "cancel" && cancelPreview && (
            <form
              onSubmit={handleConfirmCancel}
              className="rounded-md border border-red-300 bg-red-50 p-3 space-y-2.5"
            >
              <div className="text-xs text-red-950 space-y-1">
                <div>
                  Girişe kalan: <strong>{cancelPreview.daysBeforeCheckIn} gün</strong>
                </div>
                <div>
                  Alınan toplam: <strong className="font-mono">{formatTry(cancelPreview.paidTry)}</strong>
                </div>
                <div>
                  Önerilen kesinti:{" "}
                  <strong className="font-mono">{formatTry(cancelPreview.suggestedRetainedTry)}</strong>
                </div>
                <div>
                  Önerilen iade:{" "}
                  <strong className="font-mono">{formatTry(cancelPreview.suggestedRefundTry)}</strong>
                </div>
              </div>
              <div>
                <label htmlFor="cancel-refund" className="block text-xs font-semibold text-red-950 mb-1">
                  İade edilecek tutar (0 – {formatTry(cancelPreview.paidTry)})
                </label>
                <input
                  id="cancel-refund"
                  type="number"
                  step="0.01"
                  min="0"
                  max={cancelPreview.paidTry}
                  required
                  value={refundOverride}
                  onChange={(e) => setRefundOverride(e.target.value)}
                  className="w-full min-h-[44px] rounded-md border border-red-300 bg-white px-3 text-sm font-mono font-bold tabular-nums"
                />
              </div>
              <button
                type="submit"
                disabled={busy}
                className="w-full min-h-[44px] rounded-md bg-red-700 hover:bg-red-800 text-white text-sm font-semibold disabled:opacity-60"
              >
                {busy ? "İptal ediliyor..." : "İptali Onayla"}
              </button>
            </form>
          )}

          {error && (
            <div role="alert" className="rounded-md border border-red-300 bg-red-50 px-3 py-2 text-sm text-red-800">
              {error}
            </div>
          )}

          {/* Payment History */}
          <div className="pt-2 border-t border-[#e7e5e4]">
            <h3 className="text-xs font-bold text-[#1c1917] mb-2">Ödeme Geçmişi</h3>
            {payments.length === 0 ? (
              <p className="text-xs text-[#57534e]">Henüz ödeme girilmedi.</p>
            ) : (
              <ul className="space-y-1.5">
                {payments.map((p) => (
                  <li
                    key={p.id}
                    className="flex items-center justify-between gap-2 rounded-md border border-[#e7e5e4] bg-white px-3 py-2 text-xs"
                  >
                    <div className="min-w-0">
                      <div className="font-semibold text-[#1c1917]">
                        {p.kind === "REFUND" ? "İade" : "Ödeme"} · {methodLabelTr(p.method)}
                      </div>
                      <div className="text-[11px] text-[#57534e]">{paymentStatusLabelTr(p.status)}</div>
                    </div>
                    <span
                      className={`font-mono font-bold tabular-nums ${
                        p.kind === "REFUND" ? "text-red-700" : "text-[#14532d]"
                      }`}
                    >
                      {p.kind === "REFUND" ? "-" : "+"}
                      {formatTry(p.amountTry)}
                    </span>
                  </li>
                ))}
              </ul>
            )}
          </div>
        </div>
      ) : null;

  if (!open || !current) return null;

  if (variant === "docked") {
    return (
      <aside className="hidden lg:flex flex-col w-[390px] shrink-0 bg-white border-l border-[#d6d3d1] h-dvh sticky top-0">
        <div className="flex items-start justify-between gap-3 px-4 py-3.5 border-b border-[#e7e5e4] shrink-0">
          <div className="min-w-0">
            <h2 className="text-base font-bold text-[#1c1917] leading-snug">{current.guestName}</h2>
            <p className="text-xs text-[#57534e] mt-0.5 leading-snug">
              {property?.name ?? ""} · {formatDateRangeTr(current.checkIn, current.checkOut)}
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Paneli kapat"
            className="min-w-[40px] min-h-[40px] -mr-1.5 -my-1 flex items-center justify-center rounded-md text-[#57534e] hover:bg-[#f5f5f4]"
          >
            <X size={18} />
          </button>
        </div>
        <div className="overflow-y-auto px-4 py-4 flex-1">{contentBody}</div>
      </aside>
    );
  }

  return (
    <BottomSheet
      open={open && Boolean(current)}
      title={current.guestName}
      subtitle={`${property?.name ?? ""} · ${formatDateRangeTr(current.checkIn, current.checkOut)}`}
      onClose={onClose}
    >
      {contentBody}
    </BottomSheet>
  );
}
