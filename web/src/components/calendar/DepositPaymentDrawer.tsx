"use client";

import { useEffect, useState, useSyncExternalStore } from "react";
import { DayPicker, type DateRange } from "react-day-picker";
import { tr } from "date-fns/locale";
import {
  AlertCircle,
  AlertTriangle,
  ArrowRightLeft,
  Banknote,
  CalendarDays,
  Check,
  CheckCircle2,
  Clock,
  Copy,
  CreditCard,
  Landmark,
  MessageCircle,
  Pencil,
  RefreshCw,
  RotateCcw,
  Trash2,
} from "lucide-react";
import { AppDrawer } from "@/components/ui/drawer";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ApiClientError, apiRequest, generateIdempotencyKey, useStableIdempotencyKey } from "@/lib/api";
import { dateToYmd, formatIstanbulTime, formatTrRange, todayIstanbul, ymdToDate } from "@/lib/dates";
import { clearExpectedDeposit, readExpectedDeposit } from "@/lib/deposit-cache";
import { formatTry, methodLabelTr } from "@/lib/format";
import {
  PAYMENT_STATUS_STYLES,
  RESERVATION_STATUS_STYLES,
  formatReservationCode,
} from "@/lib/status";
import { buildDepositConfirmedMessage, buildWaMeHref } from "@/lib/whatsapp";
import type {
  Business,
  CancelPreviewResponse,
  MoveOptionsResponse,
  MoveTargetOption,
  PaymentMethod,
  PaymentResponse,
  PriceQuote,
  Property,
  Reservation,
  ReservationDetail,
} from "@/lib/types";

export interface MovedReservationInfo {
  reservationId: string;
  guestName: string;
  guestPhone: string;
  publicToken: string;
  checkIn: string;
  checkOut: string;
  previousPropertyId: string;
  previousPropertyName: string;
  targetPropertyName: string;
}

interface DepositPaymentDrawerProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  reservation: Reservation | null;
  property: Property | null;
  businesses?: Business[];
  onChanged: () => Promise<void>;
  onMoved?: (info: MovedReservationInfo) => void;
  onRecreateHold?: (property: Property | null, checkIn: string, checkOut: string) => void;
}

const METHOD_OPTIONS: Array<{
  value: PaymentMethod;
  label: string;
  icon: React.ComponentType<{ size?: number }>;
}> = [
  { value: "IBAN", label: "IBAN", icon: Landmark },
  { value: "POS", label: "POS", icon: CreditCard },
  { value: "CASH", label: "Nakit", icon: Banknote },
];

export function DepositPaymentDrawer({
  open,
  onOpenChange,
  reservation,
  property,
  businesses = [],
  onChanged,
  onMoved,
  onRecreateHold,
}: DepositPaymentDrawerProps) {
  const [detail, setDetail] = useState<ReservationDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const [amountInput, setAmountInput] = useState("");
  const [method, setMethod] = useState<PaymentMethod>("IBAN");
  const [bankRef, setBankRef] = useState("");
  const [lastPaidAmount, setLastPaidAmount] = useState<number | null>(null);
  const [copiedLink, setCopiedLink] = useState(false);
  const [confirmRelease, setConfirmRelease] = useState(false);

  const origin = useSyncExternalStore(
    () => () => {},
    () => window.location.origin,
    () => ""
  );

  // Inline move ("Değiştir") state
  const [moveOpen, setMoveOpen] = useState(false);
  const [moveOptions, setMoveOptions] = useState<MoveOptionsResponse | null>(null);
  const [loadingMove, setLoadingMove] = useState(false);

  // Secondary management panels
  const [secPanel, setSecPanel] = useState<"none" | "total" | "reschedule" | "cancel">("none");
  const [newTotal, setNewTotal] = useState("");
  const [reschedIn, setReschedIn] = useState("");
  const [reschedOut, setReschedOut] = useState("");
  const [reschedPendingFrom, setReschedPendingFrom] = useState<string | null>(null);
  const [reschedTotal, setReschedTotal] = useState("");
  const [reschedQuote, setReschedQuote] = useState<number | null>(null);
  const [confirmReverseId, setConfirmReverseId] = useState<string | null>(null);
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
        const expected = d.reservation.paidAmountTry === 0 ? readExpectedDeposit(d.reservation.id) : null;
        const prefill =
          expected && expected <= d.reservation.remainingAmountTry
            ? expected
            : d.reservation.remainingAmountTry;
        setAmountInput(prefill > 0 ? String(Number(prefill.toFixed(2))) : "");
        setNewTotal(String(Number(d.reservation.totalAmountTry.toFixed(2))));
        setReschedIn(d.reservation.checkIn);
        setReschedOut(d.reservation.checkOut);
        setReschedTotal(String(Number(d.reservation.totalAmountTry.toFixed(2))));
      })
      .catch((err) => {
        if (!active) return;
        setError(err instanceof ApiClientError ? err.message : "Rezervasyon detayı yüklenemedi.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [open, reservation]);

  async function refreshDetail(id: string) {
    setError(null);
    try {
      const fresh = await apiRequest<ReservationDetail>(`/api/proxy/reservations/${id}`);
      setDetail(fresh);
      setAmountInput(
        fresh.reservation.remainingAmountTry > 0
          ? String(Number(fresh.reservation.remainingAmountTry.toFixed(2)))
          : ""
      );
      setNewTotal(String(Number(fresh.reservation.totalAmountTry.toFixed(2))));
      setReschedIn(fresh.reservation.checkIn);
      setReschedOut(fresh.reservation.checkOut);
      setReschedTotal(String(Number(fresh.reservation.totalAmountTry.toFixed(2))));
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Yenileme başarısız.");
    }
  }

  const current = detail?.reservation ?? reservation;
  const payments = detail?.payments ?? [];
  const hasUnknown = payments.some(
    (p) => p.kind !== "REFUND" && (p.status === "UNKNOWN" || p.status === "PENDING")
  );
  const statusStyle = current ? RESERVATION_STATUS_STYLES[current.status] : null;
  const today = todayIstanbul();
  const isExpired = current?.status === "EXPIRED";
  const isCancelled = current?.status === "CANCELLED";
  const canPay =
    Boolean(current) &&
    (current!.status === "HOLD" || current!.status === "CONFIRMED") &&
    current!.remainingAmountTry > 0 &&
    !hasUnknown;
  const canEditTotal =
    Boolean(current) &&
    !hasUnknown &&
    (current!.status === "HOLD" || current!.status === "CONFIRMED");
  const canReschedule =
    Boolean(current) &&
    !hasUnknown &&
    (current!.status === "HOLD" ||
      current!.status === "CONFIRMED" ||
      current!.status === "PAID_IN_FULL");
  const canMove =
    Boolean(current) &&
    Boolean(onMoved) &&
    (current!.status === "HOLD" ||
      current!.status === "CONFIRMED" ||
      current!.status === "PAID_IN_FULL") &&
    current!.checkIn >= today &&
    !hasUnknown;
  const canCancel =
    Boolean(current) &&
    (current!.status === "CONFIRMED" || current!.status === "PAID_IN_FULL") &&
    current!.checkIn > today &&
    !hasUnknown;

  const currentBusiness = property
    ? businesses.find((b) => b.id === property.businessId) ?? null
    : null;

  async function handleSubmitPayment(e: React.FormEvent) {
    e.preventDefault();
    if (!current || busy) return;
    setError(null);
    const parsed = Number(amountInput.replace(",", "."));
    if (!Number.isFinite(parsed) || parsed <= 0) {
      setError("Lütfen 0'dan büyük geçerli bir tutar girin.");
      return;
    }
    if (parsed > current.remainingAmountTry) {
      setError(`Girilen tutar kalan tutardan (${formatTry(current.remainingAmountTry)}) fazla olamaz.`);
      return;
    }

    const payload = {
      method,
      amountTry: Number(parsed.toFixed(2)),
      bankReference: method !== "CASH" && bankRef.trim() ? bankRef.trim() : null,
    };
    setBusy(true);
    try {
      const resp = await apiRequest<PaymentResponse>(`/api/proxy/reservations/${current.id}/payments`, {
        method: "POST",
        body: payload,
        idempotencyKey: payIdem.getKey({ resId: current.id, ...payload }),
      });
      payIdem.reset();
      if (resp.status === "SUCCEEDED") {
        clearExpectedDeposit(current.id);
        setLastPaidAmount(payload.amountTry);
        setBankRef("");
      } else {
        setLastPaidAmount(null);
      }
      await refreshDetail(current.id);
      await onChanged();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Ödeme kaydedilemedi.");
      await refreshDetail(current.id);
    } finally {
      setBusy(false);
    }
  }

  async function handleOpenMove() {
    if (!current || moveOpen) {
      setMoveOpen(false);
      return;
    }
    setMoveOpen(true);
    setLoadingMove(true);
    setError(null);
    try {
      const opts = await apiRequest<MoveOptionsResponse>(
        `/api/proxy/reservations/${current.id}/move-options`
      );
      setMoveOptions(opts);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Taşıma seçenekleri alınamadı.");
      setMoveOpen(false);
    } finally {
      setLoadingMove(false);
    }
  }

  async function handleExecuteMove(target: MoveTargetOption) {
    if (!current || !moveOptions || busy) return;
    setBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/move`, {
        method: "POST",
        body: { targetPropertyId: target.propertyId },
        idempotencyKey: generateIdempotencyKey("move"),
      });
      await onChanged();
      onMoved?.({
        reservationId: current.id,
        guestName: current.guestName,
        guestPhone: current.guestPhone,
        publicToken: current.publicToken,
        checkIn: current.checkIn,
        checkOut: current.checkOut,
        previousPropertyId: moveOptions.currentPropertyId,
        previousPropertyName: moveOptions.currentPropertyName,
        targetPropertyName: target.name,
      });
      onOpenChange(false);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Villa değiştirilemedi.");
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
      setError("Geçerli bir toplam tutar girin.");
      return;
    }
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/total`, {
        method: "PATCH",
        body: { totalAmountTry: Number(parsed.toFixed(2)) },
      });
      setSecPanel("none");
      await refreshDetail(current.id);
      await onChanged();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Toplam güncellenemedi.");
    } finally {
      setBusy(false);
    }
  }

  function handleReschedRangeSelect(_range: DateRange | undefined, selectedDay: Date) {
    const clicked = dateToYmd(selectedDay);
    if (!reschedPendingFrom) {
      setReschedPendingFrom(clicked);
      return;
    }
    if (clicked > reschedPendingFrom) {
      const nextIn = reschedPendingFrom;
      const nextOut = clicked;
      setReschedIn(nextIn);
      setReschedOut(nextOut);
      setReschedPendingFrom(null);
      const propId = property?.id ?? current?.propertyId;
      if (propId) {
        const qs = new URLSearchParams({ checkIn: nextIn, checkOut: nextOut });
        apiRequest<PriceQuote>(`/api/proxy/properties/${propId}/quote?${qs}`)
          .then((q) => {
            setReschedQuote(q.totalAmountTry);
          })
          .catch(() => {
            setReschedQuote(null);
          });
      }
    } else {
      setReschedPendingFrom(clicked);
    }
  }

  async function handleConfirmReschedule(e: React.FormEvent) {
    e.preventDefault();
    if (!current || busy) return;
    setError(null);
    if (!reschedIn || !reschedOut || reschedOut <= reschedIn) {
      setError("Çıkış tarihi giriş tarihinden sonra olmalıdır.");
      return;
    }
    const parsed = Number(reschedTotal.replace(",", "."));
    if (!Number.isFinite(parsed) || parsed < 1) {
      setError("Geçerli bir yeni toplam tutar girin.");
      return;
    }
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/reschedule`, {
        method: "POST",
        body: {
          checkIn: reschedIn,
          checkOut: reschedOut,
          newTotalAmountTry: Number(parsed.toFixed(2)),
        },
        idempotencyKey: generateIdempotencyKey("resched"),
      });
      setSecPanel("none");
      setReschedPendingFrom(null);
      setReschedQuote(null);
      await refreshDetail(current.id);
      await onChanged();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Tarihler güncellenemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function handleReversePayment(paymentId: string) {
    if (!current || busy) return;
    setBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/payments/${paymentId}/reverse`, {
        method: "POST",
        body: { reason: "Hatalı giriş düzeltmesi" },
        idempotencyKey: generateIdempotencyKey("rev"),
      });
      setConfirmReverseId(null);
      setLastPaidAmount(null);
      await refreshDetail(current.id);
      await onChanged();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Ödeme düzeltilemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function handleReleaseHold() {
    if (!current || busy) return;
    setBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/release-hold`, { method: "POST" });
      await onChanged();
      onOpenChange(false);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Tarih boşaltılamadı.");
      setConfirmRelease(false);
    } finally {
      setBusy(false);
    }
  }

  async function handleExtendHold() {
    if (!current || busy) return;
    setBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/extend-hold`, {
        method: "POST",
        body: { extendMinutes: 120 },
      });
      await refreshDetail(current.id);
      await onChanged();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Süre uzatılamadı.");
    } finally {
      setBusy(false);
    }
  }

  async function openCancelPreview() {
    if (!current || busy) return;
    setBusy(true);
    setError(null);
    try {
      const p = await apiRequest<CancelPreviewResponse>(
        `/api/proxy/reservations/${current.id}/cancel-preview`
      );
      setCancelPreview(p);
      setRefundOverride(String(Number(p.suggestedRefundTry.toFixed(2))));
      setSecPanel("cancel");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "İptal özeti alınamadı.");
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
      setError(`İade tutarı 0 ile ${formatTry(cancelPreview.paidTry)} arasında olmalıdır.`);
      return;
    }
    const payload = {
      refundAmountTry: Number(parsedRefund.toFixed(2)),
      expectedPaidTry: cancelPreview.paidTry,
    };
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/reservations/${current.id}/cancel`, {
        method: "POST",
        body: payload,
        idempotencyKey: cancelIdem.getKey({ resId: current.id, ...payload }),
      });
      cancelIdem.reset();
      await onChanged();
      onOpenChange(false);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "İptal başarısız.");
    } finally {
      setBusy(false);
    }
  }

  async function handleCopyLink() {
    if (!current) return;
    try {
      await navigator.clipboard.writeText(`${origin || window.location.origin}/r/${current.publicToken}`);
      setCopiedLink(true);
      setTimeout(() => setCopiedLink(false), 2500);
    } catch {
      // Ignore
    }
  }

  const publicUrl = current ? `${origin}/r/${current.publicToken}` : "";
  const confirmWaHref = current
    ? buildWaMeHref(
        current.guestPhone,
        buildDepositConfirmedMessage({
          guestName: current.guestName,
          propertyName: property?.name ?? "Seçili Villa",
          checkIn: current.checkIn,
          checkOut: current.checkOut,
          paidAmountTry: lastPaidAmount ?? current.paidAmountTry,
          remainingAmountTry: current.remainingAmountTry,
          publicUrl,
          publicToken: current.publicToken,
        })
      )
    : "#";

  const drawerFooter =
    lastPaidAmount !== null && current ? (
      <div className="space-y-2">
        <a
          href={confirmWaHref}
          target="_blank"
          rel="noopener noreferrer"
          className="w-full min-h-[48px] rounded-lg bg-[#14532D] hover:bg-[#166534] text-white text-sm font-bold flex items-center justify-center gap-2"
        >
          <MessageCircle size={18} />
          <span>Onay Mesajını WhatsApp&apos;tan Gönder</span>
        </a>
        <Button variant="outline" size="lg" onClick={() => onOpenChange(false)} className="w-full">
          Bitti
        </Button>
      </div>
    ) : isExpired && onRecreateHold && current ? (
      <Button
        size="lg"
        className="w-full"
        onClick={() => {
          onOpenChange(false);
          onRecreateHold(property, current.checkIn, current.checkOut);
        }}
      >
        Aynı Tarihlere Yeniden Rezerve Et
      </Button>
    ) : canPay ? (
      <Button
        type="submit"
        form="deposit-pay-form"
        size="lg"
        disabled={busy}
        className="w-full"
      >
        {busy ? "Kaydediliyor..." : "Ödemeyi Kaydet"}
      </Button>
    ) : null;

  return (
    <AppDrawer
      open={open}
      onOpenChange={onOpenChange}
      title={current?.guestName ?? "Rezervasyon Detayı"}
      subtitle={
        current
          ? `${property?.name ?? ""} · ${formatTrRange(current.checkIn, current.checkOut)}`
          : undefined
      }
      footer={drawerFooter}
    >
      {loading && !detail ? (
        <div className="py-10 text-center text-sm text-[#57534E]">Yükleniyor...</div>
      ) : current && statusStyle ? (
        <div className="space-y-4">
          {/* Status + Code */}
          <div className="flex flex-wrap items-center justify-between gap-2">
            <Badge className={statusStyle.className}>{statusStyle.label}</Badge>
            <span className="font-mono text-xs font-semibold text-[#57534E] tabular-nums">
              {formatReservationCode(current.publicToken)}
            </span>
          </div>

          {/* Villa row with inline "Değiştir" (Move) button */}
          {property && (
            <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] px-3 py-2.5 space-y-2">
              <div className="flex items-center justify-between gap-2">
                <div className="min-w-0">
                  <div className="text-xs font-bold text-[#1C1917] truncate">{property.name}</div>
                  {currentBusiness && (
                    <div className="text-[11px] text-[#57534E] truncate">
                      {currentBusiness.name}
                      {currentBusiness.accountHolder ? ` · ${currentBusiness.accountHolder}` : ""}
                    </div>
                  )}
                </div>

                {canReschedule && (
                  <button
                    type="button"
                    onClick={() => {
                      setReschedPendingFrom(null);
                      setReschedQuote(null);
                      setSecPanel(secPanel === "reschedule" ? "none" : "reschedule");
                    }}
                    className="min-h-[34px] px-2.5 rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] text-xs font-bold text-[#1C1917] inline-flex items-center gap-1 shrink-0 cursor-pointer"
                  >
                    <CalendarDays size={13} />
                    <span>{secPanel === "reschedule" ? "Kapat" : "Tarih Değiştir"}</span>
                  </button>
                )}

                {canMove && (
                  <button
                    type="button"
                    onClick={handleOpenMove}
                    className="min-h-[34px] px-2.5 rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] text-xs font-bold text-[#14532D] inline-flex items-center gap-1 shrink-0 cursor-pointer"
                  >
                    <ArrowRightLeft size={13} />
                    <span>{moveOpen ? "Kapat" : "Değiştir"}</span>
                  </button>
                )}
              </div>

              {/* Inline reschedule ("Tarih Değiştir") panel */}
              {secPanel === "reschedule" && (
                <form
                  onSubmit={handleConfirmReschedule}
                  className="pt-2 border-t border-[#E7E5E4] space-y-2.5"
                >
                  <div className="text-[11px] font-semibold text-[#57534E]">
                    {reschedPendingFrom
                      ? "Şimdi yeni çıkış tarihini seçin"
                      : `Mevcut: ${formatTrRange(reschedIn || current.checkIn, reschedOut || current.checkOut)}`}
                  </div>
                  <div className="flex justify-center overflow-x-auto rounded-lg border border-[#E7E5E4] bg-white p-1">
                    <DayPicker
                      mode="range"
                      locale={tr}
                      weekStartsOn={1}
                      disabled={{ before: ymdToDate(todayIstanbul()) }}
                      selected={
                        reschedPendingFrom
                          ? { from: ymdToDate(reschedPendingFrom), to: undefined }
                          : {
                              from: ymdToDate(reschedIn || current.checkIn),
                              to: ymdToDate(reschedOut || current.checkOut),
                            }
                      }
                      onSelect={handleReschedRangeSelect}
                    />
                  </div>
                  <div>
                    <label htmlFor="dp-resched-total" className="block text-[11px] font-semibold text-[#57534E] mb-1">
                      Yeni Toplam Tutar (en az {formatTry(current.paidAmountTry)})
                    </label>
                    <Input
                      id="dp-resched-total"
                      type="text"
                      inputMode="decimal"
                      value={reschedTotal}
                      onChange={(e) => setReschedTotal(e.target.value)}
                      className="font-bold tabular-nums"
                    />
                    {reschedQuote !== null && (
                      <div className="mt-1.5 flex items-center justify-between gap-2 rounded-lg border border-[#E7E5E4] bg-white px-2.5 py-1.5 text-[11px]">
                        <span className="text-[#57534E] tabular-nums">
                          Liste fiyatı önerisi:{" "}
                          <strong className="text-[#1C1917]">{formatTry(reschedQuote)}</strong>
                        </span>
                        <button
                          type="button"
                          onClick={() => {
                            const suggested = Math.max(current.paidAmountTry, reschedQuote);
                            setReschedTotal(String(Number(suggested.toFixed(2))));
                          }}
                          className="font-bold text-[#14532D] hover:underline shrink-0 cursor-pointer"
                        >
                          Öneriyi Uygula
                        </button>
                      </div>
                    )}
                  </div>
                  <Button type="submit" size="sm" disabled={busy} className="w-full min-h-[42px]">
                    {busy ? "Kaydediliyor..." : "Yeni Tarihleri Kaydet"}
                  </Button>
                </form>
              )}

              {/* Inline available villas list for one-tap move */}
              {moveOpen && (
                <div className="pt-2 border-t border-[#E7E5E4] space-y-1.5">
                  {loadingMove ? (
                    <p className="text-xs text-[#57534E]">Boş alternatifler aranıyor...</p>
                  ) : !moveOptions || moveOptions.options.length === 0 ? (
                    <p className="text-xs text-[#57534E]">
                      Aynı işletmede bu tarihlerde boş başka villa yok.
                    </p>
                  ) : (
                    <>
                      <div className="text-[11px] font-semibold text-[#57534E]">
                        Bu tarihlerde boş villalar (dokununca taşınır):
                      </div>
                      {moveOptions.options.map((opt) => (
                        <button
                          key={opt.propertyId}
                          type="button"
                          disabled={busy}
                          onClick={() => handleExecuteMove(opt)}
                          className="w-full min-h-[42px] rounded-lg border border-[#86EFAC] bg-white hover:bg-[#DCFCE7]/50 px-3 py-2 flex items-center justify-between gap-2 text-left cursor-pointer disabled:opacity-50"
                        >
                          <div className="min-w-0">
                            <div className="text-xs font-bold text-[#14532D] truncate">
                              {opt.name}
                            </div>
                            <div className="text-[10px] text-[#57534E]">
                              {opt.maxGuests} kişilik
                              {opt.lowerCapacity && (
                                <span className="text-[#92400E] font-semibold ml-1">
                                  · Kapasitesi daha düşük
                                </span>
                              )}
                            </div>
                          </div>
                          <span className="text-[11px] font-bold text-[#14532D] shrink-0">
                            Buraya al
                          </span>
                        </button>
                      ))}
                    </>
                  )}
                </div>
              )}
            </div>
          )}

          {/* HOLD Expiry + +2 Saat Uzat + 2-Step Release Confirmation */}
          {current.status === "HOLD" && current.holdExpiresAt && (
            <div className="rounded-xl bg-[#FEF3C7] border border-[#F59E0B]/70 px-3 py-2.5 text-xs text-[#92400E] space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="inline-flex items-center gap-1.5 font-semibold tabular-nums">
                  <Clock size={14} />
                  {formatIstanbulTime(current.holdExpiresAt)}&apos;ye kadar tutuluyor
                </span>
                {!confirmRelease && (
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      disabled={busy || hasUnknown}
                      onClick={() => void handleExtendHold()}
                      className="min-h-[30px] px-2 rounded-md border border-[#92400E]/40 bg-white hover:bg-[#FEF3C7] font-bold text-[#92400E] disabled:opacity-50 cursor-pointer"
                    >
                      +2 Saat Uzat
                    </button>
                    <button
                      type="button"
                      disabled={busy || hasUnknown}
                      onClick={() => setConfirmRelease(true)}
                      className="font-bold underline disabled:opacity-50 cursor-pointer"
                    >
                      Vazgeçti, Tarihi Boşalt
                    </button>
                  </div>
                )}
              </div>

              {confirmRelease && (
                <div className="flex items-center justify-between gap-2 pt-2 border-t border-[#F59E0B]/40">
                  <span className="font-semibold">Tarih hemen boşa düşecek. Emin misiniz?</span>
                  <div className="flex items-center gap-1.5 shrink-0">
                    <button
                      type="button"
                      onClick={() => setConfirmRelease(false)}
                      className="min-h-[34px] px-2.5 rounded-md border border-[#92400E]/40 bg-white text-[#92400E] font-bold cursor-pointer"
                    >
                      Hayır
                    </button>
                    <button
                      type="button"
                      disabled={busy}
                      onClick={handleReleaseHold}
                      className="min-h-[34px] px-2.5 rounded-md bg-red-700 text-white font-bold cursor-pointer disabled:opacity-50"
                    >
                      Evet, Boşalt
                    </button>
                  </div>
                </div>
              )}
            </div>
          )}

          {/* UNKNOWN Bank Query Banner */}
          {hasUnknown && (
            <div className="rounded-xl bg-[#EDE9FE] border border-[#C4B5FD] p-3 text-xs text-[#6D28D9] space-y-2">
              <div className="flex items-start gap-2">
                <AlertCircle size={16} className="shrink-0 mt-0.5" />
                <div>
                  <strong>Bekleyen bir ödeme kaydı var.</strong> Bu işlem sonuçlanmadan yeni ödeme
                  girilemez veya iptal yapılamaz.
                </div>
              </div>
              <Button
                variant="outline"
                size="sm"
                onClick={() => refreshDetail(current.id)}
                className="border-[#C4B5FD] text-[#6D28D9] hover:bg-white"
              >
                <RefreshCw size={13} />
                <span>Durumu Yenile</span>
              </Button>
            </div>
          )}

          {/* EXPIRED Recovery Banner */}
          {isExpired && (
            <div className="rounded-xl bg-[#F5F5F4] border border-[#D6D3D1] p-3 text-xs text-[#57534E] flex items-start gap-2">
              <AlertTriangle size={16} className="shrink-0 mt-0.5 text-[#92400E]" />
              <div>
                <strong>Kapora gelmediği için tarih boşaldı.</strong> Müsaitse alttaki butonla
                aynı tarihler için yeniden ön rezervasyon açabilirsiniz.
              </div>
            </div>
          )}

          {/* Post-payment Success Banner */}
          {lastPaidAmount !== null && (
            <div className="rounded-xl bg-[#DCFCE7] border border-[#86EFAC] p-3 flex items-start gap-2.5 text-sm text-[#14532D]">
              <CheckCircle2 size={18} className="shrink-0 mt-0.5" />
              <div className="text-xs leading-relaxed">
                <strong className="tabular-nums">{formatTry(lastPaidAmount)}</strong> ödeme
                kaydedildi. Misafire onay mesajını WhatsApp üzerinden gönderebilirsiniz.
              </div>
            </div>
          )}

          {/* Top 3-number Summary: Tappable Toplam | Alınan | Kalan */}
          <div className="grid grid-cols-3 gap-2">
            {canEditTotal ? (
              <button
                type="button"
                onClick={() => setSecPanel(secPanel === "total" ? "none" : "total")}
                aria-label="Toplam tutarı düzenle"
                className="rounded-xl border border-[#D6D3D1] hover:border-[#14532D] bg-[#FAFAF9] px-2 py-3 text-center cursor-pointer transition-colors"
              >
                <div className="text-[11px] font-medium text-[#57534E] inline-flex items-center justify-center gap-1">
                  <span>Toplam</span>
                  <Pencil size={10} />
                </div>
                <div className="text-sm font-bold text-[#1C1917] tabular-nums mt-0.5 whitespace-nowrap">
                  {formatTry(current.totalAmountTry)}
                </div>
              </button>
            ) : (
              <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] px-2 py-3 text-center">
                <div className="text-[11px] font-medium text-[#57534E]">Toplam</div>
                <div className="text-sm font-bold text-[#1C1917] tabular-nums mt-0.5 whitespace-nowrap">
                  {formatTry(current.totalAmountTry)}
                </div>
              </div>
            )}
            <div className="rounded-xl border border-[#86EFAC] bg-[#DCFCE7]/50 px-2 py-3 text-center">
              <div className="text-[11px] font-medium text-[#14532D]">Alınan</div>
              <div className="text-sm font-bold text-[#14532D] tabular-nums mt-0.5 whitespace-nowrap">
                {formatTry(current.paidAmountTry)}
              </div>
            </div>
            <div className="rounded-xl border border-[#93C5FD] bg-[#DBEAFE]/50 px-2 py-3 text-center">
              <div className="text-[11px] font-medium text-[#1E40AF]">Kalan</div>
              <div className="text-sm font-bold text-[#1E40AF] tabular-nums mt-0.5 whitespace-nowrap">
                {formatTry(current.remainingAmountTry)}
              </div>
            </div>
          </div>

          {secPanel === "total" && (
            <form onSubmit={handleUpdateTotal} className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] p-3 space-y-2.5">
              <label htmlFor="dp-new-total" className="block text-xs font-semibold text-[#1C1917]">
                Yeni Toplam Tutar (en az {formatTry(current.paidAmountTry)})
              </label>
              <Input
                id="dp-new-total"
                type="text"
                inputMode="decimal"
                value={newTotal}
                onChange={(e) => setNewTotal(e.target.value)}
                className="font-bold tabular-nums"
              />
              <Button type="submit" size="sm" disabled={busy} className="w-full min-h-[42px]">
                Toplamı Kaydet
              </Button>
            </form>
          )}

          {error && (
            <div role="alert" className="rounded-lg border border-red-300 bg-red-50 px-3 py-2.5 text-xs text-red-800">
              {error}
            </div>
          )}

          {/* Payment Form */}
          {canPay && (
            <form id="deposit-pay-form" onSubmit={handleSubmitPayment} className="space-y-3 pt-1">
              <div>
                <div className="flex items-center justify-between mb-1">
                  <label htmlFor="dp-amount" className="text-sm font-semibold text-[#1C1917]">
                    Alınan Tutar (₺)
                  </label>
                  <button
                    type="button"
                    onClick={() =>
                      setAmountInput(String(Number(current.remainingAmountTry.toFixed(2))))
                    }
                    className="text-xs font-semibold text-[#14532D] hover:underline cursor-pointer tabular-nums"
                  >
                    Kalanın tamamı
                  </button>
                </div>
                <Input
                  id="dp-amount"
                  type="text"
                  inputMode="decimal"
                  required
                  value={amountInput}
                  onChange={(e) => setAmountInput(e.target.value)}
                  placeholder="0"
                  className="font-bold text-lg tabular-nums"
                />
              </div>

              <div>
                <div className="text-xs font-semibold text-[#57534E] mb-1.5">Ödeme Yöntemi</div>
                <div className="grid grid-cols-3 gap-2">
                  {METHOD_OPTIONS.map((opt) => {
                    const Icon = opt.icon;
                    const active = method === opt.value;
                    return (
                      <button
                        key={opt.value}
                        type="button"
                        onClick={() => setMethod(opt.value)}
                        className={`min-h-[48px] rounded-lg border flex items-center justify-center gap-1.5 text-sm font-bold cursor-pointer transition-colors ${
                          active
                            ? "bg-[#14532D] border-[#14532D] text-white"
                            : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
                        }`}
                      >
                        <Icon size={16} />
                        <span>{opt.label}</span>
                      </button>
                    );
                  })}
                </div>
              </div>

              {method !== "CASH" && (
                <div>
                  <label htmlFor="dp-bank-ref" className="block text-xs font-semibold text-[#57534E] mb-1">
                    Dekont / Banka Referansı (opsiyonel)
                  </label>
                  <Input
                    id="dp-bank-ref"
                    type="text"
                    maxLength={64}
                    value={bankRef}
                    onChange={(e) => setBankRef(e.target.value)}
                    placeholder="Örn: EFT-20261231-01"
                    className="font-mono"
                  />
                </div>
              )}
            </form>
          )}

          {/* Share link copy & guest phone */}
          <div className="flex items-center justify-between gap-2 pt-2 border-t border-[#E7E5E4]">
            <a
              href={`tel:${current.guestPhone}`}
              className="text-xs font-semibold text-[#14532D] tabular-nums hover:underline"
            >
              {current.guestPhone}
            </a>
            <button
              type="button"
              onClick={handleCopyLink}
              className="inline-flex items-center gap-1.5 text-xs font-semibold text-[#1C1917] px-2.5 py-1.5 rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] cursor-pointer"
            >
              {copiedLink ? <Check size={13} className="text-[#14532D]" /> : <Copy size={13} />}
              <span>{copiedLink ? "Kopyalandı ✓" : "Ödeme Sayfasını Kopyala"}</span>
            </button>
          </div>

          {/* Payment History */}
          <div className="pt-2 border-t border-[#E7E5E4]">
            <h3 className="text-xs font-bold text-[#1C1917] mb-2">Ödeme Geçmişi</h3>
            {payments.length === 0 ? (
              <p className="text-xs text-[#57534E]">Henüz para alınmadı.</p>
            ) : (
              <ul className="space-y-1.5">
                {payments.map((p) => {
                  const ps = PAYMENT_STATUS_STYLES[p.status];
                  const isReversal = p.kind === "REVERSAL";
                  const isRefund = p.kind === "REFUND";
                  const isReversed =
                    !isReversal &&
                    !isRefund &&
                    payments.some((x) => x.kind === "REVERSAL" && x.reversedIntentId === p.id);
                  const canReverse =
                    !isCancelled &&
                    !isExpired &&
                    !hasUnknown &&
                    !isReversal &&
                    !isRefund &&
                    p.status === "SUCCEEDED" &&
                    !isReversed;

                  return (
                    <li
                      key={p.id}
                      className="rounded-lg border border-[#E7E5E4] bg-[#FAFAF9] px-3 py-2 text-xs space-y-2"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <div className="min-w-0">
                          <div className="font-semibold text-[#1C1917]">
                            {isRefund
                              ? "İade"
                              : isReversal
                                ? "Ters Kayıt (Düzeltme)"
                                : "Ödeme"}{" "}
                            · {methodLabelTr(p.method)}
                          </div>
                          <div className="flex items-center gap-1.5 mt-1 flex-wrap">
                            <Badge className={ps.className}>{ps.shortLabel}</Badge>
                            {isReversed && (
                              <span className="rounded-full bg-[#F5F5F4] border border-[#D6D3D1] px-2 py-0.5 text-[10px] font-semibold text-[#57534E]">
                                Düzeltildi
                              </span>
                            )}
                          </div>
                        </div>

                        <div className="text-right shrink-0 space-y-1">
                          <div
                            className={`font-bold tabular-nums ${
                              isRefund || isReversal
                                ? "text-red-700"
                                : isReversed
                                  ? "text-[#78716C] line-through"
                                  : "text-[#14532D]"
                            }`}
                          >
                            {isRefund || isReversal ? "-" : "+"}
                            {formatTry(p.amountTry)}
                          </div>
                          {canReverse && confirmReverseId !== p.id && (
                            <button
                              type="button"
                              disabled={busy}
                              onClick={() => setConfirmReverseId(p.id)}
                              className="inline-flex items-center gap-1 text-[10px] font-bold text-[#78716C] hover:text-red-700 cursor-pointer"
                            >
                              <RotateCcw size={11} />
                              <span>Düzelt</span>
                            </button>
                          )}
                        </div>
                      </div>

                      {confirmReverseId === p.id && (
                        <div className="flex items-center justify-between gap-2 pt-2 border-t border-[#E7E5E4]">
                          <span className="text-[11px] font-semibold text-red-900">
                            Ters kayıt oluşturulsun mu?
                          </span>
                          <div className="flex items-center gap-1.5 shrink-0">
                            <button
                              type="button"
                              onClick={() => setConfirmReverseId(null)}
                              className="min-h-[30px] px-2 rounded border border-[#D6D3D1] bg-white text-[11px] font-semibold cursor-pointer"
                            >
                              Hayır
                            </button>
                            <button
                              type="button"
                              disabled={busy}
                              onClick={() => void handleReversePayment(p.id)}
                              className="min-h-[30px] px-2 rounded bg-red-700 text-white text-[11px] font-bold cursor-pointer disabled:opacity-50"
                            >
                              Evet, Düzelt
                            </button>
                          </div>
                        </div>
                      )}
                    </li>
                  );
                })}
              </ul>
            )}
          </div>

          {/* Destructive cancel action separated at bottom */}
          {!isCancelled && !isExpired && canCancel && (
            <div className="pt-3 border-t border-[#E7E5E4] space-y-2.5">
              <Button
                variant="outline"
                size="sm"
                disabled={busy}
                onClick={openCancelPreview}
                className="w-full min-h-[42px] border-red-200 text-red-700 hover:bg-red-50"
              >
                <Trash2 size={14} />
                <span>Rezervasyonu İptal Et</span>
              </Button>

              {secPanel === "cancel" && cancelPreview && (
                <form onSubmit={handleConfirmCancel} className="rounded-xl border border-red-200 bg-red-50 p-3 space-y-2.5">
                  <div className="text-xs text-red-950 space-y-1 tabular-nums">
                    <div>Girişe kalan: <strong>{cancelPreview.daysBeforeCheckIn} gün</strong></div>
                    <div>Alınan toplam: <strong>{formatTry(cancelPreview.paidTry)}</strong></div>
                    <div>Önerilen iade: <strong>{formatTry(cancelPreview.suggestedRefundTry)}</strong></div>
                  </div>
                  <Input
                    type="text"
                    inputMode="decimal"
                    value={refundOverride}
                    onChange={(e) => setRefundOverride(e.target.value)}
                    aria-label="İade edilecek tutar"
                    className="font-bold tabular-nums border-red-300"
                  />
                  <Button type="submit" variant="danger" size="sm" disabled={busy} className="w-full min-h-[42px]">
                    İptali Onayla
                  </Button>
                </form>
              )}
            </div>
          )}
        </div>
      ) : null}
    </AppDrawer>
  );
}
