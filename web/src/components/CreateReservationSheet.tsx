"use client";

import { useMemo, useState } from "react";
import { BottomSheet } from "@/components/BottomSheet";
import { ApiClientError, apiRequest, useStableIdempotencyKey } from "@/lib/api";
import { addDays, diffDays, todayIstanbul } from "@/lib/dates";
import { formatTry } from "@/lib/format";
import type { BookingChannel, Property, Reservation } from "@/lib/types";

interface CreateReservationSheetProps {
  open: boolean;
  properties?: Property[];
  property: Property | null;
  initialCheckIn: string;
  initialCheckOut?: string;
  onClose: () => void;
  onCreated: (res: Reservation) => void;
}

const CHANNELS: Array<{ value: BookingChannel; label: string }> = [
  { value: "WHATSAPP", label: "WhatsApp" },
  { value: "PHONE", label: "Telefon" },
  { value: "INSTAGRAM", label: "Instagram" },
  { value: "WEB", label: "Web" },
  { value: "AGENCY", label: "Acente" },
];

export function CreateReservationSheet({
  open,
  properties,
  property: initialProperty,
  initialCheckIn,
  initialCheckOut,
  onClose,
  onCreated,
}: CreateReservationSheetProps) {
  const today = todayIstanbul();
  const [selectedPropertyId, setSelectedPropertyId] = useState(
    initialProperty?.id ?? properties?.[0]?.id ?? ""
  );
  const property =
    properties?.find((p) => p.id === selectedPropertyId) ?? initialProperty ?? properties?.[0] ?? null;
  const safeCheckIn = initialCheckIn >= today ? initialCheckIn : today;
  const defaultOut =
    initialCheckOut && initialCheckOut > safeCheckIn ? initialCheckOut : addDays(safeCheckIn, 2);

  const [checkIn, setCheckIn] = useState(safeCheckIn);
  const [checkOut, setCheckOut] = useState(defaultOut);
  const [guestName, setGuestName] = useState("");
  const [guestPhone, setGuestPhone] = useState("");
  const [channel, setChannel] = useState<BookingChannel>("WHATSAPP");
  const [agencyCommission, setAgencyCommission] = useState("10");
  const [totalOverride, setTotalOverride] = useState(() => {
    const nights = Math.max(1, diffDays(safeCheckIn, defaultOut));
    return property ? (property.nightlyRateTry * nights).toFixed(2) : "";
  });
  const [totalEditedManually, setTotalEditedManually] = useState(false);
  const [notes, setNotes] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const idempotency = useStableIdempotencyKey("hold");

  const nights = useMemo(() => Math.max(0, diffDays(checkIn, checkOut)), [checkIn, checkOut]);
  const suggestedTotal = useMemo(() => {
    if (!property || nights < 1) return 0;
    return Number((property.nightlyRateTry * nights).toFixed(2));
  }, [property, nights]);

  const effectiveTotalInput = totalEditedManually
    ? totalOverride
    : suggestedTotal > 0
      ? suggestedTotal.toFixed(2)
      : "";

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (!property || submitting) return;
    setError(null);

    const parsedTotal = Number(effectiveTotalInput.replace(",", "."));
    if (!Number.isFinite(parsedTotal) || parsedTotal < 1) {
      setError("Lütfen geçerli bir toplam tutar girin (en az 1,00 ₺).");
      return;
    }

    const commissionRatio =
      channel === "AGENCY" ? Math.min(0.5, Math.max(0, Number(agencyCommission) / 100 || 0.1)) : undefined;

    const payload = {
      propertyId: property.id,
      guestName: guestName.trim(),
      guestPhone: guestPhone.trim(),
      channel,
      checkIn,
      checkOut,
      totalAmountTry: Number(parsedTotal.toFixed(2)),
      ...(commissionRatio !== undefined ? { agencyCommissionRatio: Number(commissionRatio.toFixed(2)) } : {}),
      ...(notes.trim() ? { notes: notes.trim() } : {}),
    };

    setSubmitting(true);
    try {
      const created = await apiRequest<Reservation>("/api/proxy/reservations/holds", {
        method: "POST",
        body: payload,
        idempotencyKey: idempotency.getKey(payload),
      });
      idempotency.reset();
      onCreated(created);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Rezervasyon oluşturulamadı.");
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <BottomSheet
      open={open && Boolean(property)}
      title="Yeni Rezervasyon (HOLD)"
      subtitle={property ? `${property.name} — ${property.businessName}` : undefined}
      onClose={onClose}
    >
      <form onSubmit={handleSubmit} className="space-y-3.5">
        {properties && properties.length > 1 && (
          <div>
            <label htmlFor="res-prop" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Bungalov / Villa
            </label>
            <select
              id="res-prop"
              value={property?.id ?? ""}
              onChange={(e) => {
                setSelectedPropertyId(e.target.value);
                setTotalEditedManually(false);
              }}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-sm"
            >
              {properties.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} — {p.businessName}
                </option>
              ))}
            </select>
          </div>
        )}

        <div className="grid grid-cols-2 gap-2.5">
          <div>
            <label htmlFor="res-in" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Giriş Tarihi
            </label>
            <input
              id="res-in"
              type="date"
              required
              min={today}
              value={checkIn}
              onChange={(e) => {
                const nextIn = e.target.value;
                setCheckIn(nextIn);
                if (checkOut <= nextIn) {
                  setCheckOut(addDays(nextIn, 1));
                }
              }}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-sm font-mono tabular-nums"
            />
          </div>
          <div>
            <label htmlFor="res-out" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Çıkış Tarihi
            </label>
            <input
              id="res-out"
              type="date"
              required
              min={addDays(checkIn, 1)}
              value={checkOut}
              onChange={(e) => setCheckOut(e.target.value)}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-sm font-mono tabular-nums"
            />
          </div>
        </div>

        <div>
          <label htmlFor="res-guest" className="block text-xs font-semibold text-[#1c1917] mb-1">
            Misafir Adı Soyadı
          </label>
          <input
            id="res-guest"
            type="text"
            required
            maxLength={120}
            value={guestName}
            onChange={(e) => setGuestName(e.target.value)}
            placeholder="Örn. Ayşe Yılmaz"
            className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-sm"
          />
        </div>

        <div>
          <label htmlFor="res-phone" className="block text-xs font-semibold text-[#1c1917] mb-1">
            Telefon
          </label>
          <input
            id="res-phone"
            type="tel"
            required
            maxLength={32}
            value={guestPhone}
            onChange={(e) => setGuestPhone(e.target.value)}
            placeholder="+90 555 000 00 00"
            className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-sm font-mono tabular-nums"
          />
        </div>

        <div className="grid grid-cols-2 gap-2.5">
          <div>
            <label htmlFor="res-channel" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Kanal
            </label>
            <select
              id="res-channel"
              value={channel}
              onChange={(e) => setChannel(e.target.value as BookingChannel)}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-sm"
            >
              {CHANNELS.map((c) => (
                <option key={c.value} value={c.value}>
                  {c.label}
                </option>
              ))}
            </select>
          </div>

          <div>
            <label htmlFor="res-total" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Toplam Tutar (₺)
            </label>
            <input
              id="res-total"
              type="number"
              step="0.01"
              min="1"
              required
              value={effectiveTotalInput}
              onChange={(e) => {
                setTotalEditedManually(true);
                setTotalOverride(e.target.value);
              }}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-sm font-mono font-bold tabular-nums"
            />
          </div>
        </div>

        <p className="text-[11px] text-[#57534e]">
          {nights} gece × {formatTry(property?.nightlyRateTry)} = öneri {formatTry(suggestedTotal)}. Kapora tutarını
          ödeme alındığında elle girebilirsiniz.
        </p>

        {channel === "AGENCY" && (
          <div>
            <label htmlFor="res-comm" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Acente Komisyon Oranı (%)
            </label>
            <input
              id="res-comm"
              type="number"
              min="0"
              max="50"
              step="1"
              value={agencyCommission}
              onChange={(e) => setAgencyCommission(e.target.value)}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-sm font-mono tabular-nums"
            />
          </div>
        )}

        <div>
          <label htmlFor="res-notes" className="block text-xs font-semibold text-[#1c1917] mb-1">
            Not (opsiyonel)
          </label>
          <textarea
            id="res-notes"
            rows={2}
            maxLength={500}
            value={notes}
            onChange={(e) => setNotes(e.target.value)}
            placeholder="Erken giriş, bebek yatağı vb."
            className="w-full rounded-md border border-[#d6d3d1] px-3 py-2 text-sm"
          />
        </div>

        {error && (
          <div role="alert" className="rounded-md border border-red-300 bg-red-50 px-3 py-2 text-sm text-red-800">
            {error}
          </div>
        )}

        <button
          type="submit"
          disabled={submitting || nights < 1}
          className="w-full min-h-[46px] rounded-md bg-[#14532d] hover:bg-[#166534] disabled:opacity-60 text-white text-sm font-semibold"
        >
          {submitting ? "Kaydediliyor..." : "Rezervasyonu Aç (3 Saat Opsiyon)"}
        </button>
      </form>
    </BottomSheet>
  );
}
