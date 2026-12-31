"use client";

import { useEffect, useState } from "react";
import { DayPicker, type DateRange } from "react-day-picker";
import { tr } from "date-fns/locale";
import { CalendarDays, MessageCircle, Search, Users } from "lucide-react";
import { AppDrawer } from "@/components/ui/drawer";
import { Button } from "@/components/ui/button";
import { ApiClientError, apiRequest } from "@/lib/api";
import {
  addDays,
  dateToYmd,
  diffDays,
  formatTrRange,
  getNextWeekend,
  getUpcomingWeekend,
  todayIstanbul,
  weekdayIndex,
  ymdToDate,
} from "@/lib/dates";
import { formatTry } from "@/lib/format";
import { buildMultiQuoteMessage, buildSingleQuoteMessage, buildWaMeHref } from "@/lib/whatsapp";
import type { AvailablePropertiesResponse, AvailablePropertyOption } from "@/lib/types";

interface VacancyFinderDrawerProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  businessId?: string;
  onSelectForHold: (option: AvailablePropertyOption, checkIn: string, checkOut: string) => void;
}

const GUEST_CHIPS = [
  { label: "Tümü", value: 0 },
  { label: "2+ Kişi", value: 2 },
  { label: "4+ Kişi", value: 4 },
  { label: "6+ Kişi", value: 6 },
];

export function VacancyFinderDrawer({
  open,
  onOpenChange,
  businessId,
  onSelectForHold,
}: VacancyFinderDrawerProps) {
  const today = todayIstanbul();
  const isSaturday = weekdayIndex(today) === 6;
  const thisWeekend = getUpcomingWeekend(today);
  const nextWeekend = getNextWeekend(today);
  const tomorrow = { checkIn: addDays(today, 1), checkOut: addDays(today, 2) };

  const [preset, setPreset] = useState<"this" | "next" | "tomorrow" | "custom">("this");
  const [checkIn, setCheckIn] = useState(thisWeekend.checkIn);
  const [checkOut, setCheckOut] = useState(thisWeekend.checkOut);
  const [pendingFrom, setPendingFrom] = useState<string | null>(null);
  const [showPicker, setShowPicker] = useState(false);
  const [minGuests, setMinGuests] = useState(0);

  const [data, setData] = useState<AvailablePropertiesResponse | null>(null);
  const [fetchedKey, setFetchedKey] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const activeKey = `${businessId ?? ""}|${checkIn}|${checkOut}|${reloadNonce}`;

  useEffect(() => {
    if (!open || checkOut <= checkIn) return;
    let active = true;
    const reqKey = `${businessId ?? ""}|${checkIn}|${checkOut}|${reloadNonce}`;
    const qs = new URLSearchParams({ checkIn, checkOut });
    if (businessId) qs.set("businessId", businessId);

    apiRequest<AvailablePropertiesResponse>(`/api/proxy/properties/available?${qs}`)
      .then((res) => {
        if (!active) return;
        setData(res);
        setFetchedKey(reqKey);
        setError(null);
      })
      .catch((err) => {
        if (!active) return;
        // Clear stale results on error so wrong availability/prices are never shown
        setData(null);
        setFetchedKey(reqKey);
        setError(err instanceof ApiClientError ? err.message : "Boş villalar yüklenemedi.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });

    return () => {
      active = false;
    };
  }, [businessId, checkIn, checkOut, open, reloadNonce]);

  const isStale = loading || fetchedKey !== activeKey;
  const nights = Math.max(1, diffDays(checkIn, checkOut));
  const rawOptions = isStale || error || pendingFrom ? [] : data?.properties ?? [];
  const filtered = rawOptions.filter((p) => (minGuests > 0 ? p.maxGuests >= minGuests : true));

  function applyPreset(next: "this" | "next" | "tomorrow") {
    setPreset(next);
    setPendingFrom(null);
    setShowPicker(false);
    const range = next === "this" ? thisWeekend : next === "next" ? nextWeekend : tomorrow;
    if (range.checkIn === checkIn && range.checkOut === checkOut) {
      if (error) {
        setError(null);
        setLoading(true);
        setReloadNonce((n) => n + 1);
      }
      return;
    }
    setCheckIn(range.checkIn);
    setCheckOut(range.checkOut);
    setData(null);
    setError(null);
    setLoading(true);
  }

  function handleRangeSelect(_range: DateRange | undefined, selectedDay: Date) {
    const clicked = dateToYmd(selectedDay);
    setPreset("custom");
    if (!pendingFrom) {
      // First click starts a brand new range instead of extending the previous one
      setPendingFrom(clicked);
      return;
    }
    if (clicked > pendingFrom) {
      const sameRange = pendingFrom === checkIn && clicked === checkOut;
      setPendingFrom(null);
      setShowPicker(false);
      if (sameRange) {
        if (error) {
          setError(null);
          setLoading(true);
          setReloadNonce((n) => n + 1);
        }
        return;
      }
      setCheckIn(pendingFrom);
      setCheckOut(clicked);
      setData(null);
      setError(null);
      setLoading(true);
    } else {
      setPendingFrom(clicked);
    }
  }

  const multiQuoteHref =
    filtered.length >= 2
      ? buildWaMeHref(
          null,
          buildMultiQuoteMessage({
            checkIn,
            checkOut,
            nights,
            options: filtered,
          })
        )
      : "#";

  const footer =
    filtered.length >= 2 ? (
      <a
        href={multiQuoteHref}
        target="_blank"
        rel="noopener noreferrer"
        className="w-full min-h-[48px] rounded-lg bg-[#14532D] hover:bg-[#166534] text-white text-sm font-bold flex items-center justify-center gap-2 transition-colors"
      >
        <MessageCircle size={18} />
        <span>Hepsini WhatsApp&apos;tan Gönder ({filtered.length} yer)</span>
      </a>
    ) : null;

  return (
    <AppDrawer
      open={open}
      onOpenChange={onOpenChange}
      title="Boş Yer Bul"
      subtitle={
        pendingFrom
          ? `Giriş: ${pendingFrom} · Çıkış tarihini seçin`
          : `${formatTrRange(checkIn, checkOut)} · ${nights} gece`
      }
      footer={footer}
    >
      <div className="space-y-4">
        {/* Quick Date Chips */}
        <div className="space-y-2">
          <div className="grid grid-cols-2 gap-1.5">
            <button
              type="button"
              onClick={() => applyPreset("this")}
              className={`min-h-[42px] px-2.5 rounded-lg border text-xs font-bold cursor-pointer transition-colors ${
                preset === "this"
                  ? "bg-[#14532D] border-[#14532D] text-white"
                  : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
              }`}
            >
              {isSaturday ? "Bu Gece (Cmt–Paz)" : "Bu Hafta Sonu"}
            </button>
            <button
              type="button"
              onClick={() => applyPreset("next")}
              className={`min-h-[42px] px-2.5 rounded-lg border text-xs font-bold cursor-pointer transition-colors ${
                preset === "next"
                  ? "bg-[#14532D] border-[#14532D] text-white"
                  : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
              }`}
            >
              Gelecek Hafta Sonu
            </button>
            <button
              type="button"
              onClick={() => applyPreset("tomorrow")}
              className={`min-h-[42px] px-2.5 rounded-lg border text-xs font-bold cursor-pointer transition-colors ${
                preset === "tomorrow"
                  ? "bg-[#14532D] border-[#14532D] text-white"
                  : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
              }`}
            >
              Yarın
            </button>
            <button
              type="button"
              onClick={() => {
                setPreset("custom");
                setPendingFrom(null);
                setShowPicker((prev) => !prev);
              }}
              className={`min-h-[42px] px-2.5 rounded-lg border text-xs font-bold inline-flex items-center justify-center gap-1 cursor-pointer transition-colors ${
                preset === "custom" || showPicker
                  ? "bg-[#DCFCE7] border-[#14532D] text-[#14532D]"
                  : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
              }`}
            >
              <CalendarDays size={14} />
              <span>Tarih Seç</span>
            </button>
          </div>

          {showPicker && (
            <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] p-2 space-y-1.5">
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
                  disabled={{ before: ymdToDate(today) }}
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

        {/* Guest Capacity Chips */}
        <div className="space-y-1.5">
          <div className="text-xs font-semibold text-[#57534E] inline-flex items-center gap-1">
            <Users size={13} />
            <span>Kişi sayısı</span>
          </div>
          <div className="grid grid-cols-4 gap-1.5">
            {GUEST_CHIPS.map((chip) => (
              <button
                key={chip.value}
                type="button"
                onClick={() => setMinGuests(chip.value)}
                className={`min-h-[40px] rounded-lg border text-xs font-bold cursor-pointer transition-colors ${
                  minGuests === chip.value
                    ? "bg-[#1C1917] border-[#1C1917] text-white"
                    : "bg-white border-[#D6D3D1] text-[#1C1917] hover:bg-[#F5F5F4]"
                }`}
              >
                {chip.label}
              </button>
            ))}
          </div>
        </div>

        {error && (
          <div role="alert" className="rounded-lg border border-red-300 bg-red-50 px-3 py-2 text-xs text-red-800">
            {error}
          </div>
        )}

        {/* Results */}
        {pendingFrom ? (
          <div className="py-8 text-center text-xs font-medium text-[#57534E]">
            Sonuçları görmek için çıkış tarihini seçin.
          </div>
        ) : isStale ? (
          <div className="py-10 text-center text-sm text-[#57534E]">Boş yerler aranıyor...</div>
        ) : error ? null : filtered.length === 0 ? (
          <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] px-4 py-8 text-center space-y-3">
            <Search size={22} className="mx-auto text-[#A8A29E]" />
            <div className="text-sm font-bold text-[#1C1917]">Bu tarihlerde boş yer yok.</div>
            <p className="text-xs text-[#57534E]">
              Farklı bir tarih veya daha düşük kişi sayısı seçmeyi deneyin.
            </p>
            <Button
              variant="outline"
              size="sm"
              onClick={() => {
                setMinGuests(0);
                setPreset("custom");
                setPendingFrom(null);
                setShowPicker(true);
              }}
            >
              Başka Tarih Seç
            </Button>
          </div>
        ) : (
          <div className="space-y-2.5">
            <div className="text-xs font-semibold text-[#57534E] tabular-nums">
              {filtered.length} boş yer bulundu ({nights} gece)
            </div>

            <ul className="space-y-2.5">
              {filtered.map((opt) => {
                const quoteHref = buildWaMeHref(
                  null,
                  buildSingleQuoteMessage({
                    propertyName: opt.name,
                    maxGuests: opt.maxGuests,
                    checkIn,
                    checkOut,
                    nights,
                    totalAmountTry: opt.suggestedTotalTry,
                  })
                );

                return (
                  <li
                    key={opt.id}
                    className="rounded-xl border border-[#E7E5E4] bg-white p-3.5 space-y-3"
                  >
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0">
                        <div className="text-sm font-bold text-[#1C1917] truncate">{opt.name}</div>
                        <div className="text-xs text-[#57534E] tabular-nums mt-0.5">
                          {opt.businessName} · {opt.maxGuests} kişilik
                        </div>
                      </div>
                      <div className="text-right shrink-0 tabular-nums">
                        <div className="text-sm font-extrabold text-[#14532D] whitespace-nowrap">
                          {formatTry(opt.suggestedTotalTry)}
                        </div>
                        <div className="text-[10px] text-[#57534E]">{nights} gece toplam</div>
                      </div>
                    </div>

                    <div className="grid grid-cols-2 gap-2">
                      <a
                        href={quoteHref}
                        target="_blank"
                        rel="noopener noreferrer"
                        className="min-h-[42px] rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] text-xs font-bold text-[#1C1917] flex items-center justify-center gap-1.5"
                      >
                        <MessageCircle size={15} className="text-[#14532D]" />
                        <span>Fiyatı Gönder</span>
                      </a>
                      <Button
                        size="sm"
                        className="min-h-[42px] text-xs font-bold"
                        onClick={() => onSelectForHold(opt, checkIn, checkOut)}
                      >
                        Yer Ayır
                      </Button>
                    </div>
                  </li>
                );
              })}
            </ul>
          </div>
        )}
      </div>
    </AppDrawer>
  );
}
