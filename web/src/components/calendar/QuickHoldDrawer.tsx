"use client";

import { useEffect, useState, useSyncExternalStore } from "react";
import { DayPicker, type DateRange } from "react-day-picker";
import { tr } from "date-fns/locale";
import {
  AlertTriangle,
  CalendarDays,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Copy,
  Lock,
  MessageCircle,
} from "lucide-react";
import { AppDrawer } from "@/components/ui/drawer";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ApiClientError, apiRequest, useStableIdempotencyKey } from "@/lib/api";
import {
  addDays,
  dateToYmd,
  diffDays,
  formatIstanbulTime,
  formatTrRange,
  todayIstanbul,
  ymdToDate,
} from "@/lib/dates";
import { saveExpectedDeposit } from "@/lib/deposit-cache";
import { formatTry } from "@/lib/format";
import { formatReservationCode } from "@/lib/status";
import { buildHoldGuestMessage, buildWaMeHref, formatTrPhoneInput } from "@/lib/whatsapp";
import type {
  AvailablePropertiesResponse,
  AvailablePropertyOption,
  BookingChannel,
  Business,
  PriceQuote,
  Property,
  Reservation,
} from "@/lib/types";

interface QuickHoldDrawerProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  properties: Property[];
  businesses?: Business[];
  initialProperty: Property | null;
  initialCheckIn: string;
  initialCheckOut?: string;
  initialGuestCount?: string;
  initialTotalTry?: number;
  onCreated: () => Promise<void>;
}

const CHANNELS: Array<{ value: BookingChannel; label: string }> = [
  { value: "WHATSAPP", label: "WhatsApp" },
  { value: "INSTAGRAM", label: "Instagram" },
  { value: "PHONE", label: "Telefon" },
  { value: "WEB", label: "Web" },
  { value: "AGENCY", label: "Acente" },
];

export function QuickHoldDrawer({
  open,
  onOpenChange,
  properties,
  businesses = [],
  initialProperty,
  initialCheckIn,
  initialCheckOut,
  initialGuestCount,
  initialTotalTry,
  onCreated,
}: QuickHoldDrawerProps) {
  const defaultProp = initialProperty ?? properties[0] ?? null;
  const defaultCheckOut = initialCheckOut && initialCheckOut > initialCheckIn
    ? initialCheckOut
    : addDays(initialCheckIn, 2);
  const initialNights = Math.max(1, diffDays(initialCheckIn, defaultCheckOut));

  const [drawerMode, setDrawerMode] = useState<"guest" | "block">("guest");
  const [blockReason, setBlockReason] = useState("Bakım / Özel kullanım");
  const [dynamicPriceApplied, setDynamicPriceApplied] = useState(false);

  const [propertyId, setPropertyId] = useState(defaultProp?.id ?? "");
  const [checkIn, setCheckIn] = useState(initialCheckIn);
  const [checkOut, setCheckOut] = useState(defaultCheckOut);
  const [pendingFrom, setPendingFrom] = useState<string | null>(null);
  const [showDatePicker, setShowDatePicker] = useState(false);

  const [guestName, setGuestName] = useState("");
  const [guestPhone, setGuestPhone] = useState("");
  const [totalAmount, setTotalAmount] = useState(
    initialTotalTry && initialTotalTry > 0
      ? String(Math.round(initialTotalTry))
      : defaultProp
        ? String(Math.round(defaultProp.nightlyRateTry * initialNights))
        : ""
  );
  const [depositAmount, setDepositAmount] = useState("");

  // Optional collapsed details
  const [detailsOpen, setDetailsOpen] = useState(false);
  const [guestCount, setGuestCount] = useState(initialGuestCount ?? "");
  const [channel, setChannel] = useState<BookingChannel>("WHATSAPP");
  const [notes, setNotes] = useState("");

  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [conflictAlternatives, setConflictAlternatives] = useState<AvailablePropertyOption[] | null>(null);
  const [loadingAlternatives, setLoadingAlternatives] = useState(false);

  // Post-create confirmation state (drawer stays open)
  const [createdRes, setCreatedRes] = useState<Reservation | null>(null);
  const [createdDepositTry, setCreatedDepositTry] = useState<number | null>(null);
  const [copiedLink, setCopiedLink] = useState(false);
  const origin = useSyncExternalStore(
    () => () => {},
    () => window.location.origin,
    () => ""
  );

  const idem = useStableIdempotencyKey("hold");

  const selectedProperty = properties.find((p) => p.id === propertyId) ?? null;
  const nights = Math.max(1, diffDays(checkIn, checkOut));

  async function applyQuoteFor(propId: string, nextIn: string, nextOut: string) {
    if (!propId || nextOut <= nextIn) return;
    try {
      const qs = new URLSearchParams({ checkIn: nextIn, checkOut: nextOut });
      const q = await apiRequest<PriceQuote>(`/api/proxy/properties/${propId}/quote?${qs}`);
      setTotalAmount(String(Math.round(q.totalAmountTry)));
      setDynamicPriceApplied(q.usesDynamicPricing);
    } catch {
      const prop = properties.find((p) => p.id === propId);
      if (prop) {
        setTotalAmount(String(Math.round(prop.nightlyRateTry * Math.max(1, diffDays(nextIn, nextOut)))));
      }
      setDynamicPriceApplied(false);
    }
  }

  useEffect(() => {
    if (!open || !defaultProp?.id || (initialTotalTry && initialTotalTry > 0)) return;
    let active = true;
    const qs = new URLSearchParams({ checkIn: initialCheckIn, checkOut: defaultCheckOut });
    apiRequest<PriceQuote>(`/api/proxy/properties/${defaultProp.id}/quote?${qs}`)
      .then((q) => {
        if (!active) return;
        setTotalAmount(String(Math.round(q.totalAmountTry)));
        setDynamicPriceApplied(q.usesDynamicPricing);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, [defaultCheckOut, defaultProp?.id, initialCheckIn, initialTotalTry, open]);

  function handleSelectNights(n: number) {
    const nextOut = addDays(checkIn, n);
    setCheckOut(nextOut);
    setPendingFrom(null);
    setShowDatePicker(false);
    setConflictAlternatives(null);
    void applyQuoteFor(propertyId, checkIn, nextOut);
  }

  function handleRangeSelect(_range: DateRange | undefined, selectedDay: Date) {
    const clicked = dateToYmd(selectedDay);
    if (!pendingFrom) {
      // First click starts a brand new range instead of extending the previous one
      setPendingFrom(clicked);
      return;
    }
    if (clicked > pendingFrom) {
      setCheckIn(pendingFrom);
      setCheckOut(clicked);
      void applyQuoteFor(propertyId, pendingFrom, clicked);
      setPendingFrom(null);
      setConflictAlternatives(null);
      setShowDatePicker(false);
    } else {
      setPendingFrom(clicked);
    }
  }

  async function handleSubmitBlock(e: React.FormEvent) {
    e.preventDefault();
    if (submitting) return;
    setError(null);
    if (!propertyId) {
      setError("Lütfen bir villa veya bungalov seçin.");
      return;
    }
    if (checkOut <= checkIn) {
      setError("Bitiş tarihi başlangıç tarihinden sonra olmalıdır.");
      return;
    }
    setSubmitting(true);
    try {
      await apiRequest("/api/proxy/blocks", {
        method: "POST",
        body: {
          propertyId,
          startDate: checkIn,
          endDate: checkOut,
          reason: blockReason.trim() || "Bakım / Özel kullanım",
        },
      });
      await onCreated();
      onOpenChange(false);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Tarih kapatılamadı.");
    } finally {
      setSubmitting(false);
    }
  }

  function handlePickAlternative(alt: AvailablePropertyOption) {
    setPropertyId(alt.id);
    setTotalAmount(String(Math.round(alt.suggestedTotalTry)));
    setError(null);
    setConflictAlternatives(null);
    idem.reset();
  }

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (submitting || createdRes) return;
    setError(null);
    setConflictAlternatives(null);

    if (!propertyId) {
      setError("Lütfen bir villa veya bungalov seçin.");
      return;
    }
    if (checkOut <= checkIn) {
      setError("Çıkış tarihi giriş tarihinden sonra olmalıdır.");
      return;
    }
    if (!guestName.trim()) {
      setError("Lütfen misafir adı soyadı girin.");
      return;
    }
    const cleanDigits = guestPhone.replace(/\D/g, "");
    if (cleanDigits.length < 10) {
      setError("Lütfen geçerli bir WhatsApp telefon numarası girin.");
      return;
    }

    const parsedTotal = Number(totalAmount.replace(",", "."));
    if (!Number.isFinite(parsedTotal) || parsedTotal < 1) {
      setError("Lütfen geçerli bir toplam ücret (₺) girin.");
      return;
    }

    const parsedDeposit = depositAmount.trim() ? Number(depositAmount.replace(",", ".")) : null;
    if (parsedDeposit !== null && (!Number.isFinite(parsedDeposit) || parsedDeposit < 0 || parsedDeposit > parsedTotal)) {
      setError("Kapora tutarı 0 ile toplam tutar arasında olmalıdır.");
      return;
    }

    const combinedNotes = [
      guestCount.trim() ? `${guestCount.trim()} kişi` : "",
      notes.trim(),
    ]
      .filter(Boolean)
      .join(" · ");

    const payload = {
      propertyId,
      guestName: guestName.trim(),
      guestPhone: guestPhone.trim(),
      channel,
      checkIn,
      checkOut,
      totalAmountTry: Number(parsedTotal.toFixed(2)),
      notes: combinedNotes || null,
    };

    setSubmitting(true);
    try {
      // Never optimistic: wait for backend 201 or 409 Conflict
      const res = await apiRequest<Reservation>("/api/proxy/reservations/holds", {
        method: "POST",
        body: payload,
        idempotencyKey: idem.getKey(payload),
      });
      idem.reset();
      if (parsedDeposit && parsedDeposit > 0) {
        saveExpectedDeposit(res.id, parsedDeposit);
      }
      setCreatedRes(res);
      setCreatedDepositTry(parsedDeposit && parsedDeposit > 0 ? parsedDeposit : null);
      await onCreated();
    } catch (err) {
      if (err instanceof ApiClientError && err.status === 409) {
        // Keep all form inputs intact and fetch available alternatives for the same dates
        setError("Bu villa seçili tarihlerde dolu. Formunuz korundu; aşağıdan müsait başka bir villa seçebilirsiniz.");
        setLoadingAlternatives(true);
        try {
          const qs = new URLSearchParams({ checkIn, checkOut });
          const avail = await apiRequest<AvailablePropertiesResponse>(
            `/api/proxy/properties/available?${qs}`
          );
          setConflictAlternatives(avail.properties.filter((p) => p.id !== propertyId));
        } catch {
          setConflictAlternatives([]);
        } finally {
          setLoadingAlternatives(false);
        }
      } else {
        setError(err instanceof ApiClientError ? err.message : "Ön rezervasyon oluşturulamadı.");
      }
    } finally {
      setSubmitting(false);
    }
  }

  async function handleCopyLink() {
    if (!createdRes) return;
    const url = `${origin || window.location.origin}/r/${createdRes.publicToken}`;
    try {
      await navigator.clipboard.writeText(url);
      setCopiedLink(true);
      setTimeout(() => setCopiedLink(false), 2500);
    } catch {
      // Fallback ignored cleanly
    }
  }

  const holdMinutesLabel = (() => {
    if (!createdRes?.holdExpiresAt) return "Süre sınırlı";
    const diffMin = Math.round((new Date(createdRes.holdExpiresAt).getTime() - new Date(createdRes.createdAt).getTime()) / 60_000);
    const timeStr = formatIstanbulTime(createdRes.holdExpiresAt);
    if (diffMin > 0 && diffMin <= 25) return `15 dk (saat ${timeStr}'e kadar)`;
    return `${timeStr} saatine kadar`;
  })();

  const createdPublicUrl = createdRes
    ? `${origin}/r/${createdRes.publicToken}`
    : "";
  const createdWaHref = createdRes
    ? buildWaMeHref(
        createdRes.guestPhone,
        buildHoldGuestMessage({
          guestName: createdRes.guestName,
          propertyName:
            properties.find((p) => p.id === createdRes.propertyId)?.name ?? "Seçili Villa",
          checkIn: createdRes.checkIn,
          checkOut: createdRes.checkOut,
          totalAmountTry: createdRes.totalAmountTry,
          depositAmountTry: createdDepositTry,
          holdMinutesLabel,
          publicUrl: createdPublicUrl,
          publicToken: createdRes.publicToken,
        })
      )
    : "#";

  const createdProperty = createdRes
    ? properties.find((p) => p.id === createdRes.propertyId) ?? null
    : null;
  const createdBusiness = createdProperty
    ? businesses.find((b) => b.id === createdProperty.businessId) ?? null
    : null;

  const parsedTotalForChips = Number(totalAmount.replace(",", "."));
  const validTotalForChips = Number.isFinite(parsedTotalForChips) && parsedTotalForChips > 0;

  const drawerFooter = createdRes ? (
    <div className="space-y-2">
      <a
        href={createdWaHref}
        target="_blank"
        rel="noopener noreferrer"
        className="w-full min-h-[48px] rounded-lg bg-[#14532D] hover:bg-[#166534] text-white text-sm font-bold flex items-center justify-center gap-2 transition-colors"
      >
        <MessageCircle size={18} />
        <span>WhatsApp&apos;tan Gönder</span>
      </a>
      <div className="grid grid-cols-2 gap-2">
        <Button variant="outline" size="lg" onClick={handleCopyLink} className="w-full text-xs">
          {copiedLink ? <Check size={16} className="text-[#14532D]" /> : <Copy size={16} />}
          <span>{copiedLink ? "Kopyalandı ✓" : "Ödeme Sayfasını Kopyala"}</span>
        </Button>
        <Button variant="secondary" size="lg" onClick={() => onOpenChange(false)} className="w-full">
          Bitti
        </Button>
      </div>
    </div>
  ) : drawerMode === "block" ? (
    <Button
      type="submit"
      form="quick-block-form"
      size="lg"
      disabled={submitting || properties.length === 0}
      className="w-full"
    >
      <Lock size={16} />
      <span>{submitting ? "Kapatılıyor..." : "Tarihi Kapat"}</span>
    </Button>
  ) : (
    <Button
      type="submit"
      form="quick-hold-form"
      size="lg"
      disabled={submitting || properties.length === 0}
      className="w-full"
    >
      {submitting ? "Kontrol ediliyor..." : "Yer Ayır (3 saat tutulur)"}
    </Button>
  );

  return (
    <AppDrawer
      open={open}
      onOpenChange={onOpenChange}
      title={
        createdRes
          ? "Ön Rezervasyon Oluşturuldu"
          : drawerMode === "block"
            ? "Tarihi Kapat"
            : "Hızlı Ön Rezervasyon"
      }
      subtitle={
        createdRes
          ? `${formatReservationCode(createdRes.publicToken)} · ${formatTrRange(createdRes.checkIn, createdRes.checkOut)}`
          : `${selectedProperty?.name ?? "Villa seçin"} · ${formatTrRange(checkIn, checkOut)} (${nights} gece)`
      }
      footer={drawerFooter}
    >
      {!createdRes && (
        <div className="grid grid-cols-2 gap-1 rounded-lg border border-[#E7E5E4] bg-[#F5F5F4] p-1 mb-4">
          <button
            type="button"
            onClick={() => {
              setDrawerMode("guest");
              setError(null);
            }}
            className={`min-h-[38px] rounded-md text-xs font-bold cursor-pointer ${
              drawerMode === "guest" ? "bg-white text-[#14532D] border border-[#E7E5E4]" : "text-[#57534E]"
            }`}
          >
            Misafir
          </button>
          <button
            type="button"
            onClick={() => {
              setDrawerMode("block");
              setError(null);
            }}
            className={`min-h-[38px] rounded-md text-xs font-bold inline-flex items-center justify-center gap-1 cursor-pointer ${
              drawerMode === "block" ? "bg-white text-[#1C1917] border border-[#E7E5E4]" : "text-[#57534E]"
            }`}
          >
            <Lock size={13} />
            <span>Tarihi Kapat</span>
          </button>
        </div>
      )}

      {!createdRes && drawerMode === "block" ? (
        <form id="quick-block-form" onSubmit={handleSubmitBlock} className="space-y-4">
          {error && (
            <div role="alert" className="rounded-xl border border-red-300 bg-red-50 p-3 text-xs text-red-900">
              {error}
            </div>
          )}

          <div>
            <label htmlFor="qb-property" className="block text-xs font-semibold text-[#57534E] mb-1">
              Villa / Bungalov
            </label>
            <select
              id="qb-property"
              value={propertyId}
              onChange={(e) => setPropertyId(e.target.value)}
              className="w-full min-h-[46px] rounded-lg border border-[#D6D3D1] bg-white px-3 text-[16px] font-semibold text-[#1C1917]"
            >
              {properties.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} — {p.maxGuests} kişi
                </option>
              ))}
            </select>
          </div>

          <div>
            <div className="text-xs font-semibold text-[#57534E] mb-1.5">
              Gece sayısı · <span className="text-[#1C1917] tabular-nums">{formatTrRange(checkIn, checkOut)}</span>
            </div>
            <div className="grid grid-cols-4 gap-1.5">
              {[1, 2, 3].map((n) => (
                <button
                  key={n}
                  type="button"
                  onClick={() => handleSelectNights(n)}
                  className={`min-h-[44px] rounded-lg border text-xs font-bold cursor-pointer ${
                    !showDatePicker && nights === n
                      ? "bg-[#1C1917] border-[#1C1917] text-white"
                      : "bg-white border-[#D6D3D1] text-[#1C1917]"
                  }`}
                >
                  {n} Gece
                </button>
              ))}
              <button
                type="button"
                onClick={() => {
                  setPendingFrom(null);
                  setShowDatePicker((prev) => !prev);
                }}
                className="min-h-[44px] rounded-lg border border-[#D6D3D1] bg-white text-xs font-bold text-[#1C1917] inline-flex items-center justify-center gap-1 cursor-pointer"
              >
                <CalendarDays size={14} />
                <span>Tarih</span>
              </button>
            </div>
            {showDatePicker && (
              <div className="mt-2 rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] p-2 flex justify-center overflow-x-auto">
                <DayPicker
                  mode="range"
                  locale={tr}
                  weekStartsOn={1}
                  disabled={{ before: ymdToDate(todayIstanbul()) }}
                  selected={
                    pendingFrom
                      ? { from: ymdToDate(pendingFrom), to: undefined }
                      : { from: ymdToDate(checkIn), to: ymdToDate(checkOut) }
                  }
                  onSelect={handleRangeSelect}
                />
              </div>
            )}
          </div>

          <div>
            <label htmlFor="qb-reason" className="block text-sm font-medium text-[#1C1917] mb-1">
              Kapatma Sebebi
            </label>
            <Input
              id="qb-reason"
              maxLength={160}
              value={blockReason}
              onChange={(e) => setBlockReason(e.target.value)}
              placeholder="Örn: Havuz bakımı, aile kullanımı"
            />
            <div className="flex flex-wrap gap-1.5 mt-2">
              {["Bakım / Tadilat", "Kişisel Kullanım", "Havuz Temizliği"].map((preset) => (
                <button
                  key={preset}
                  type="button"
                  onClick={() => setBlockReason(preset)}
                  className="min-h-[30px] px-2.5 rounded-full border border-[#D6D3D1] bg-[#FAFAF9] text-[11px] font-semibold text-[#57534E] cursor-pointer"
                >
                  {preset}
                </button>
              ))}
            </div>
          </div>
        </form>
      ) : createdRes ? (
        <div className="space-y-4">
          <div className="rounded-xl bg-[#FEF3C7] border border-[#F59E0B] p-4 flex items-start gap-3">
            <CheckCircle2 size={20} className="text-[#92400E] shrink-0 mt-0.5" />
            <div className="text-sm text-[#92400E] space-y-1">
              <div className="font-bold">Tarihler geçici olarak ayrıldı</div>
              <p className="text-xs leading-relaxed">
                <strong className="tabular-nums">{formatIstanbulTime(createdRes.holdExpiresAt)}</strong>
                &apos;ye kadar tutuluyor. Aşağıdaki butonla misafirin WhatsApp sohbetini hazır mesaj ve ödeme
                bilgileriyle açabilirsiniz.
              </p>
            </div>
          </div>

          {createdBusiness && (
            <div className="rounded-xl border border-[#86EFAC] bg-[#DCFCE7]/40 px-3.5 py-2.5 text-xs text-[#14532D] space-y-0.5">
              <div className="font-bold">{createdBusiness.name}</div>
              {createdBusiness.accountHolder && (
                <div>Hesap sahibi: <strong>{createdBusiness.accountHolder}</strong></div>
              )}
            </div>
          )}

          <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] divide-y divide-[#E7E5E4] text-sm">
            <div className="flex justify-between px-3.5 py-2.5">
              <span className="text-[#57534E]">Rezervasyon Kodu</span>
              <span className="font-mono font-semibold text-[#1C1917] tabular-nums">
                {formatReservationCode(createdRes.publicToken)}
              </span>
            </div>
            <div className="flex justify-between px-3.5 py-2.5">
              <span className="text-[#57534E]">Villa</span>
              <span className="font-semibold text-[#1C1917]">
                {properties.find((p) => p.id === createdRes.propertyId)?.name ?? "—"}
              </span>
            </div>
            <div className="flex justify-between px-3.5 py-2.5">
              <span className="text-[#57534E]">Misafir</span>
              <span className="font-semibold text-[#1C1917]">{createdRes.guestName}</span>
            </div>
            <div className="flex justify-between px-3.5 py-2.5">
              <span className="text-[#57534E]">Toplam Tutar</span>
              <span className="font-bold text-[#1C1917] tabular-nums">
                {formatTry(createdRes.totalAmountTry)}
              </span>
            </div>
            {createdDepositTry !== null && (
              <div className="flex justify-between px-3.5 py-2.5">
                <span className="text-[#57534E]">Beklenen Kapora</span>
                <span className="font-bold text-[#14532D] tabular-nums">
                  {formatTry(createdDepositTry)}
                </span>
              </div>
            )}
          </div>
        </div>
      ) : (
        <form id="quick-hold-form" onSubmit={handleSubmit} className="space-y-4">
          {/* 409 Conflict Banner + One-Tap Alternative Villas */}
          {error && (
            <div
              role="alert"
              className="rounded-xl border border-red-300 bg-red-50 p-3 text-sm text-red-900 space-y-2.5"
            >
              <div className="flex items-start gap-2">
                <AlertTriangle size={18} className="text-red-700 shrink-0 mt-0.5" />
                <span className="font-medium leading-snug">{error}</span>
              </div>

              {loadingAlternatives && (
                <p className="text-xs text-red-800">Müsait alternatif villalar aranıyor...</p>
              )}

              {conflictAlternatives && conflictAlternatives.length > 0 && (
                <div className="pt-2 border-t border-red-200 space-y-1.5">
                  <div className="text-xs font-bold text-red-950">
                    Aynı tarihlerde ({formatTrRange(checkIn, checkOut)}) müsait diğer villalar:
                  </div>
                  <div className="space-y-1.5">
                    {conflictAlternatives.map((alt) => (
                      <button
                        key={alt.id}
                        type="button"
                        onClick={() => handlePickAlternative(alt)}
                        className="w-full min-h-[44px] rounded-lg border border-[#86EFAC] bg-white hover:bg-[#DCFCE7]/50 px-3 py-2 flex items-center justify-between gap-2 text-left cursor-pointer"
                      >
                        <div className="min-w-0">
                          <div className="text-xs font-bold text-[#14532D] truncate">{alt.name}</div>
                          <div className="text-[11px] text-[#57534E]">
                            {alt.businessName} · {alt.maxGuests} kişi
                          </div>
                        </div>
                        <span className="text-xs font-bold text-[#14532D] tabular-nums shrink-0">
                          {formatTry(alt.suggestedTotalTry)}
                        </span>
                      </button>
                    ))}
                  </div>
                </div>
              )}

              {conflictAlternatives && conflictAlternatives.length === 0 && !loadingAlternatives && (
                <p className="text-xs text-red-800">Bu tarihlerde boş başka villa bulunamadı.</p>
              )}
            </div>
          )}

          {/* Villa Selector (pre-filled from tapped cell) */}
          <div>
            <label htmlFor="qh-property" className="block text-xs font-semibold text-[#57534E] mb-1">
              Villa / Bungalov
            </label>
            <select
              id="qh-property"
              value={propertyId}
              onChange={(e) => {
                setPropertyId(e.target.value);
                setConflictAlternatives(null);
                void applyQuoteFor(e.target.value, checkIn, checkOut);
              }}
              className="w-full min-h-[46px] rounded-lg border border-[#D6D3D1] bg-white px-3 text-[16px] font-semibold text-[#1C1917] focus:outline-none focus:ring-2 focus:ring-[#14532D]"
            >
              {properties.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} — {p.maxGuests} kişi
                </option>
              ))}
            </select>
          </div>

          {/* 1. Night Quick Selection */}
          <div>
            <div className="text-xs font-semibold text-[#57534E] mb-1.5">
              Gece sayısı · <span className="text-[#1C1917] tabular-nums">{formatTrRange(checkIn, checkOut)}</span>
            </div>
            <div className="grid grid-cols-4 gap-1.5">
              {[1, 2, 3].map((n) => (
                <button
                  key={n}
                  type="button"
                  onClick={() => handleSelectNights(n)}
                  className={`min-h-[44px] rounded-lg border text-xs font-bold cursor-pointer transition-colors ${
                    !showDatePicker && nights === n
                      ? "bg-[#14532D] border-[#14532D] text-white"
                      : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
                  }`}
                >
                  {n} Gece
                </button>
              ))}
              <button
                type="button"
                onClick={() => {
                  setPendingFrom(null);
                  setShowDatePicker((prev) => !prev);
                }}
                className={`min-h-[44px] rounded-lg border text-xs font-bold inline-flex items-center justify-center gap-1 cursor-pointer transition-colors ${
                  showDatePicker || nights > 3
                    ? "bg-[#DCFCE7] border-[#14532D] text-[#14532D]"
                    : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
                }`}
              >
                <CalendarDays size={14} />
                <span>Tarih Seç</span>
              </button>
            </div>

            {showDatePicker && (
              <div className="mt-2 rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] p-2 space-y-1.5">
                <div className="text-[11px] font-semibold text-[#57534E] text-center">
                  {pendingFrom
                    ? "Şimdi çıkış tarihini seçin"
                    : "Yeni aralık için giriş tarihine dokunun"}
                </div>
                <div className="flex justify-center overflow-x-auto">
                  <DayPicker
                    mode="range"
                    locale={tr}
                    weekStartsOn={1}
                    disabled={{ before: ymdToDate(todayIstanbul()) }}
                    selected={
                      pendingFrom
                        ? { from: ymdToDate(pendingFrom), to: undefined }
                        : { from: ymdToDate(checkIn), to: ymdToDate(checkOut) }
                    }
                    onSelect={handleRangeSelect}
                  />
                </div>
              </div>
            )}
          </div>

          {/* 2. Misafir Adı Soyadı */}
          <div>
            <label htmlFor="qh-guest" className="block text-sm font-medium text-[#1C1917] mb-1">
              Misafir Adı Soyadı
            </label>
            <Input
              id="qh-guest"
              required
              value={guestName}
              onChange={(e) => setGuestName(e.target.value)}
              placeholder="Örn: Ayşe Yılmaz"
              autoComplete="off"
            />
          </div>

          {/* 3. WhatsApp Telefonu */}
          <div>
            <label htmlFor="qh-phone" className="block text-sm font-medium text-[#1C1917] mb-1">
              WhatsApp Telefonu
            </label>
            <Input
              id="qh-phone"
              type="tel"
              required
              value={guestPhone}
              onChange={(e) => setGuestPhone(formatTrPhoneInput(e.target.value))}
              placeholder="+90 5XX XXX XX XX"
              className="tabular-nums"
              autoComplete="off"
            />
          </div>

          {/* 4 & 5. Total & Deposit side-by-side (manual entry, decimal keypad + quick chips) */}
          <div className="space-y-2">
            <div className="grid grid-cols-2 gap-2.5">
              <div>
                <label htmlFor="qh-total" className="block text-xs font-semibold text-[#1C1917] mb-1">
                  Toplam Ücret (₺)
                </label>
                <Input
                  id="qh-total"
                  type="text"
                  inputMode="decimal"
                  required
                  value={totalAmount}
                  onChange={(e) => setTotalAmount(e.target.value)}
                  placeholder="19000"
                  className="font-bold tabular-nums"
                />
              </div>

              <div>
                <label htmlFor="qh-deposit" className="block text-xs font-semibold text-[#1C1917] mb-1">
                  Kapora Tutarı (₺)
                </label>
                <Input
                  id="qh-deposit"
                  type="text"
                  inputMode="decimal"
                  value={depositAmount}
                  onChange={(e) => setDepositAmount(e.target.value)}
                  placeholder="Örn: 6000"
                  className="font-bold tabular-nums"
                />
              </div>
            </div>

            {dynamicPriceApplied && (
              <p className="text-[11px] font-semibold text-[#14532D]">
                Hafta sonu veya özel tarih fiyatı otomatik uygulandı.
              </p>
            )}

            {validTotalForChips && (
              <div className="flex items-center gap-1.5">
                <span className="text-[11px] font-medium text-[#57534E] shrink-0">Hızlı kapora:</span>
                {[
                  { label: "%30", val: Math.round(parsedTotalForChips * 0.3) },
                  { label: "%50", val: Math.round(parsedTotalForChips * 0.5) },
                  { label: "1 Gece", val: Math.round(parsedTotalForChips / nights) },
                ].map((chip) => (
                  <button
                    key={chip.label}
                    type="button"
                    onClick={() => setDepositAmount(String(chip.val))}
                    className="min-h-[32px] px-2.5 rounded-full border border-[#D6D3D1] bg-[#FAFAF9] hover:bg-[#DCFCE7] hover:border-[#14532D] hover:text-[#14532D] text-[11px] font-semibold text-[#1C1917] cursor-pointer tabular-nums"
                  >
                    {chip.label}
                  </button>
                ))}
              </div>
            )}
          </div>

          {/* 6. Collapsed optional details */}
          <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9]">
            <button
              type="button"
              onClick={() => setDetailsOpen((prev) => !prev)}
              className="w-full min-h-[44px] px-3 flex items-center justify-between text-xs font-semibold text-[#57534E] cursor-pointer"
            >
              <span>+ Detay ekle (kişi sayısı, kanal, not)</span>
              {detailsOpen ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
            </button>

            {detailsOpen && (
              <div className="px-3 pb-3 space-y-3 border-t border-[#E7E5E4] pt-3">
                <div className="grid grid-cols-2 gap-2">
                  <div>
                    <label htmlFor="qh-guests" className="block text-xs font-medium text-[#57534E] mb-1">
                      Kişi Sayısı
                    </label>
                    <Input
                      id="qh-guests"
                      type="number"
                      min={1}
                      max={30}
                      value={guestCount}
                      onChange={(e) => setGuestCount(e.target.value)}
                      placeholder="4"
                      className="tabular-nums"
                    />
                  </div>
                  <div>
                    <label htmlFor="qh-channel" className="block text-xs font-medium text-[#57534E] mb-1">
                      Kanal
                    </label>
                    <select
                      id="qh-channel"
                      value={channel}
                      onChange={(e) => setChannel(e.target.value as BookingChannel)}
                      className="w-full min-h-[46px] rounded-lg border border-[#D6D3D1] bg-white px-2.5 text-[16px] text-[#1C1917]"
                    >
                      {CHANNELS.map((c) => (
                        <option key={c.value} value={c.value}>
                          {c.label}
                        </option>
                      ))}
                    </select>
                  </div>
                </div>

                <div>
                  <label htmlFor="qh-note" className="block text-xs font-medium text-[#57534E] mb-1">
                    Not
                  </label>
                  <textarea
                    id="qh-note"
                    rows={2}
                    maxLength={400}
                    value={notes}
                    onChange={(e) => setNotes(e.target.value)}
                    placeholder="Örn: Bebek yatağı, geç giriş 17:00"
                    className="w-full rounded-lg border border-[#D6D3D1] bg-white px-3 py-2 text-[16px] text-[#1C1917] focus:outline-none focus:ring-2 focus:ring-[#14532D]"
                  />
                </div>
              </div>
            )}
          </div>
        </form>
      )}
    </AppDrawer>
  );
}
