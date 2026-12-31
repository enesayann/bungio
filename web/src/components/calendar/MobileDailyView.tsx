"use client";

import { ArrowDownLeft, ArrowUpRight, ChevronLeft, ChevronRight, Lock, Plus } from "lucide-react";
import {
  addDays,
  dateSequence,
  diffDays,
  formatDayHeaderTr,
  formatIstanbulTime,
  formatMonthShortYearTr,
  formatTrFullDate,
  formatTrRange,
  todayIstanbul,
} from "@/lib/dates";
import { formatTry, shortGuestName } from "@/lib/format";
import { RESERVATION_STATUS_STYLES } from "@/lib/status";
import { Badge } from "@/components/ui/badge";
import { cn } from "@/lib/utils";
import type { HousekeepingStatus, Property, PropertyBlock, Reservation } from "@/lib/types";

interface MobileDailyViewProps {
  fromDate: string;
  selectedDate: string;
  properties: Property[];
  reservations: Reservation[];
  blocks?: PropertyBlock[];
  onSelectDate: (ymd: string) => void;
  onShiftWeek: (deltaDays: number) => void;
  onJumpToday: () => void;
  onOpenQuickHold: (property: Property, day: string, suggestedCheckOut?: string) => void;
  onOpenReservation: (reservation: Reservation, property: Property) => void;
  onTapBlock?: (block: PropertyBlock, property: Property) => void;
  onHousekeepingChange?: (property: Property, next: HousekeepingStatus) => void;
}

const HK_STYLES: Record<
  HousekeepingStatus,
  { label: string; cls: string; next: HousekeepingStatus }
> = {
  READY: {
    label: "Girişe Hazır",
    cls: "bg-[#DCFCE7] text-[#14532D] border border-[#86EFAC]",
    next: "NEEDS_CLEANING",
  },
  NEEDS_CLEANING: {
    label: "Temizlik Bekliyor",
    cls: "bg-[#FEF2F2] text-[#B91C1C] border border-[#FECACA]",
    next: "IN_PROGRESS",
  },
  IN_PROGRESS: {
    label: "Temizleniyor",
    cls: "bg-[#FEF3C7] text-[#92400E] border border-[#F59E0B]/60",
    next: "READY",
  },
};

const ACCENT_STRIPE: Record<string, string> = {
  HOLD: "border-l-4 border-l-[#F59E0B]",
  CONFIRMED: "border-l-4 border-l-[#3B82F6]",
  PAID_IN_FULL: "border-l-4 border-l-[#14532D]",
};

export function MobileDailyView({
  fromDate,
  selectedDate,
  properties,
  reservations,
  blocks = [],
  onSelectDate,
  onShiftWeek,
  onJumpToday,
  onOpenQuickHold,
  onOpenReservation,
  onTapBlock,
  onHousekeepingChange,
}: MobileDailyViewProps) {
  const days = dateSequence(fromDate, 7);
  const today = todayIstanbul();
  const activeReservations = reservations.filter(
    (r) => r.status !== "CANCELLED" && r.status !== "EXPIRED"
  );

  return (
    <div className="space-y-3">
      {/* Sticky/Compact 7-Day Vertical-First Date Strip (zero horizontal overflow at 375px) */}
      <section className="bg-white border border-[#E7E5E4] rounded-2xl p-3 space-y-2.5">
        <div className="flex items-center justify-between gap-2">
          <button
            type="button"
            onClick={() => onShiftWeek(-7)}
            aria-label="Önceki hafta"
            className="w-9 h-9 rounded-lg border border-[#D6D3D1] bg-white text-[#1C1917] flex items-center justify-center shrink-0 cursor-pointer"
          >
            <ChevronLeft size={16} />
          </button>

          <div className="text-center min-w-0">
            <div className="text-sm font-bold text-[#1C1917] tabular-nums">
              {formatMonthShortYearTr(selectedDate)}
            </div>
          </div>

          <div className="flex items-center gap-1.5 shrink-0">
            <button
              type="button"
              onClick={onJumpToday}
              className="min-h-[36px] px-2.5 rounded-lg border border-[#D6D3D1] bg-white text-xs font-semibold text-[#1C1917] cursor-pointer"
            >
              Bugün
            </button>
            <button
              type="button"
              onClick={() => onShiftWeek(7)}
              aria-label="Sonraki hafta"
              className="w-9 h-9 rounded-lg border border-[#D6D3D1] bg-white text-[#1C1917] flex items-center justify-center cursor-pointer"
            >
              <ChevronRight size={16} />
            </button>
          </div>
        </div>

        {/* Equal 7-column day pills */}
        <div className="grid grid-cols-7 gap-1">
          {days.map((day) => {
            const hdr = formatDayHeaderTr(day);
            const isSelected = day === selectedDate;
            const isTd = day === today;

            const hasHold = activeReservations.some(
              (r) => r.status === "HOLD" && r.checkIn <= day && day < r.checkOut
            );
            const hasConfirmed = activeReservations.some(
              (r) => r.status === "CONFIRMED" && r.checkIn <= day && day < r.checkOut
            );
            const hasPaid = activeReservations.some(
              (r) => r.status === "PAID_IN_FULL" && r.checkIn <= day && day < r.checkOut
            );

            return (
              <button
                key={day}
                type="button"
                onClick={() => onSelectDate(day)}
                aria-pressed={isSelected}
                aria-label={`${day} seç`}
                className={cn(
                  "min-h-[58px] rounded-xl flex flex-col items-center justify-center gap-0.5 transition-colors cursor-pointer border",
                  isSelected
                    ? "bg-[#14532D] border-[#14532D] text-white"
                    : isTd
                      ? "bg-[#DCFCE7]/60 border-[#86EFAC] text-[#14532D]"
                      : "bg-[#FAFAF9] border-[#E7E5E4] text-[#1C1917]"
                )}
              >
                <span
                  className={cn(
                    "text-[10px] font-semibold uppercase leading-none",
                    isSelected ? "text-white/80" : "text-[#57534E]"
                  )}
                >
                  {hdr.weekday}
                </span>
                <span className="text-sm font-bold tabular-nums leading-tight mt-0.5">
                  {hdr.day}
                </span>
                <span className="flex items-center justify-center gap-0.5 h-1.5 mt-0.5" aria-hidden="true">
                  {hasHold && (
                    <span
                      className={cn(
                        "w-1.5 h-1.5 rounded-full",
                        isSelected ? "bg-[#FDE68A]" : "bg-[#F59E0B]"
                      )}
                    />
                  )}
                  {hasConfirmed && (
                    <span
                      className={cn(
                        "w-1.5 h-1.5 rounded-full",
                        isSelected ? "bg-[#BFDBFE]" : "bg-[#3B82F6]"
                      )}
                    />
                  )}
                  {hasPaid && (
                    <span
                      className={cn(
                        "w-1.5 h-1.5 rounded-full",
                        isSelected ? "bg-[#86EFAC]" : "bg-[#14532D]"
                      )}
                    />
                  )}
                </span>
              </button>
            );
          })}
        </div>
      </section>

      {/* Selected Day Label */}
      <div className="flex items-center justify-between px-1">
        <h2 className="text-sm font-bold text-[#1C1917] tabular-nums">
          {formatTrFullDate(selectedDate)}
        </h2>
        <span className="text-xs font-medium text-[#57534E] tabular-nums">
          {properties.length} tesis
        </span>
      </div>

      {/* Full-Width Vertical Villa Cards */}
      <ul className="space-y-2.5">
        {properties.map((prop) => {
          const propRes = activeReservations.filter((r) => r.propertyId === prop.id);
          const propBlocks = blocks.filter((b) => b.propertyId === prop.id);
          const staying = propRes.find((r) => r.checkIn <= selectedDate && selectedDate < r.checkOut) ?? null;
          const blocking = propBlocks.find((b) => b.startDate <= selectedDate && selectedDate < b.endDate) ?? null;
          const departing = propRes.find((r) => r.checkOut === selectedDate) ?? null;
          const hkStatus: HousekeepingStatus = prop.housekeepingStatus ?? "READY";
          const hk = HK_STYLES[hkStatus];

          // Case 0: Blocked (manual maintenance or external iCal)
          if (!staying && blocking) {
            const isIcal = blocking.source === "ICAL";
            const nights = Math.max(1, diffDays(blocking.startDate, blocking.endDate));
            return (
              <li
                key={prop.id}
                className={cn(
                  "bg-white border border-[#E7E5E4] rounded-2xl overflow-hidden border-l-4",
                  isIcal ? "border-l-[#A855F7]" : "border-l-[#78716C]"
                )}
              >
                {departing && (
                  <button
                    type="button"
                    onClick={() => onOpenReservation(departing, prop)}
                    className="w-full px-3.5 py-2 bg-[#FAFAF9] border-b border-[#E7E5E4] flex items-center justify-between gap-2 text-left cursor-pointer"
                  >
                    <span className="inline-flex items-center gap-1.5 text-xs font-semibold text-[#57534E] truncate">
                      <ArrowUpRight size={14} className="text-[#92400E] shrink-0" />
                      <span className="truncate">
                        Çıkış: <strong className="text-[#1C1917]">{shortGuestName(departing.guestName)}</strong>
                      </span>
                    </span>
                    <span className="text-[11px] font-semibold text-[#14532D] shrink-0">Detay</span>
                  </button>
                )}

                <button
                  type="button"
                  onClick={() => onTapBlock?.(blocking, prop)}
                  className="w-full p-3.5 flex items-center justify-between gap-3 text-left cursor-pointer"
                >
                  <div className="min-w-0 space-y-1">
                    <div className="flex items-center gap-2 flex-wrap">
                      <span className="text-sm font-bold text-[#1C1917] truncate">{prop.name}</span>
                      <Badge
                        className={
                          isIcal
                            ? "bg-[#F3E8FF] text-[#6B21A8] border border-[#C084FC]"
                            : "bg-[#F5F5F4] text-[#44403C] border border-[#A8A29E]"
                        }
                      >
                        <Lock size={11} className="mr-1" />
                        {isIcal ? "Dış Takvim" : "Kapalı"}
                      </Badge>
                    </div>
                    <div className="text-xs font-semibold text-[#44403C] truncate">
                      {blocking.reason}
                    </div>
                    <div className="text-[11px] text-[#57534E] tabular-nums">
                      {formatTrRange(blocking.startDate, blocking.endDate)} ({nights} gece)
                    </div>
                  </div>
                  <span className="text-xs font-semibold text-[#57534E] shrink-0">Yönet</span>
                </button>
              </li>
            );
          }

          // Case A & B: Vacant afternoon (optionally with morning checkout)
          if (!staying) {
            const isPastDay = selectedDate < today;
            const nextDay = addDays(selectedDate, 1);
            const nextNightOccupied =
              propRes.some((r) => r.checkIn <= nextDay && nextDay < r.checkOut) ||
              propBlocks.some((b) => b.startDate <= nextDay && nextDay < b.endDate);
            const suggestedCheckOut = nextNightOccupied ? nextDay : addDays(selectedDate, 2);
            return (
              <li
                key={prop.id}
                className="bg-white border border-[#E7E5E4] rounded-2xl overflow-hidden"
              >
                {departing && (
                  <button
                    type="button"
                    onClick={() => onOpenReservation(departing, prop)}
                    className="w-full px-3.5 py-2 bg-[#FAFAF9] border-b border-[#E7E5E4] flex items-center justify-between gap-2 text-left cursor-pointer"
                  >
                    <span className="inline-flex items-center gap-1.5 text-xs font-semibold text-[#57534E] truncate">
                      <ArrowUpRight size={14} className="text-[#92400E] shrink-0" />
                      <span className="truncate">
                        Çıkış: <strong className="text-[#1C1917]">{shortGuestName(departing.guestName)}</strong>
                      </span>
                    </span>
                    <span className="text-[11px] font-semibold text-[#14532D] shrink-0">
                      Detay
                    </span>
                  </button>
                )}

                <div className="p-3.5 flex items-center justify-between gap-3">
                  <div className="min-w-0 space-y-1">
                    <div className="flex items-center gap-2 flex-wrap">
                      <span className="text-sm font-bold text-[#1C1917] truncate">
                        {prop.name}
                      </span>
                      {prop.active ? (
                        <Badge className="bg-[#DCFCE7] text-[#14532D] border border-[#86EFAC]">
                          Boş
                        </Badge>
                      ) : (
                        <Badge className="bg-[#F5F5F4] text-[#57534E] border border-[#D6D3D1]">
                          Pasif
                        </Badge>
                      )}
                      {onHousekeepingChange && prop.active && (selectedDate === today || hkStatus !== "READY") && (
                        <button
                          type="button"
                          onClick={() => onHousekeepingChange(prop, hk.next)}
                          className={cn(
                            "rounded-full px-2 py-0.5 text-[10px] font-bold cursor-pointer",
                            hk.cls
                          )}
                        >
                          {hk.label}
                        </button>
                      )}
                    </div>
                    <div className="text-xs text-[#57534E] tabular-nums">
                      {prop.maxGuests} kişilik · {formatTry(prop.nightlyRateTry)} / gece
                    </div>
                  </div>

                  {!isPastDay && prop.active && (
                    <button
                      type="button"
                      onClick={() => onOpenQuickHold(prop, selectedDate, suggestedCheckOut)}
                      className="min-h-[44px] px-3.5 rounded-xl bg-[#14532D] hover:bg-[#166534] text-white text-xs font-bold inline-flex items-center gap-1 shrink-0 cursor-pointer"
                    >
                      <Plus size={15} strokeWidth={2.5} />
                      <span>Yer Tut</span>
                    </button>
                  )}
                </div>
              </li>
            );
          }

          // Case C: Occupied / HOLD (with optional morning turnover row above)
          const style = RESERVATION_STATUS_STYLES[staying.status];
          const nights = Math.max(1, diffDays(staying.checkIn, staying.checkOut));
          const isCheckInDay = staying.checkIn === selectedDate;

          return (
            <li
              key={prop.id}
              className={cn(
                "bg-white border border-[#E7E5E4] rounded-2xl overflow-hidden",
                ACCENT_STRIPE[staying.status]
              )}
            >
              {departing && (
                <button
                  type="button"
                  onClick={() => onOpenReservation(departing, prop)}
                  className="w-full px-3.5 py-2 bg-[#FEF3C7]/45 border-b border-[#F59E0B]/40 flex items-center justify-between gap-2 text-left cursor-pointer"
                >
                  <span className="inline-flex items-center gap-1.5 text-xs font-semibold text-[#57534E] truncate">
                    <ArrowUpRight size={14} className="text-[#92400E] shrink-0" />
                    <span className="truncate">
                      Çıkış: <strong className="text-[#1C1917]">{shortGuestName(departing.guestName)}</strong>
                    </span>
                  </span>
                  <span className="text-[10px] font-bold text-[#92400E] bg-white border border-[#F59E0B]/60 rounded-full px-2 py-0.5 shrink-0">
                    Bugün Devir (Temizlik)
                  </span>
                </button>
              )}

              <button
                type="button"
                onClick={() => onOpenReservation(staying, prop)}
                className="w-full p-3.5 flex items-center justify-between gap-3 text-left cursor-pointer"
              >
                <div className="min-w-0 space-y-1">
                  <div className="flex items-center gap-2 flex-wrap">
                    <span className="text-sm font-bold text-[#1C1917] truncate">
                      {prop.name}
                    </span>
                    <Badge className={style.className}>{style.shortLabel}</Badge>
                  </div>

                  <div className="inline-flex items-center gap-1 text-xs font-semibold text-[#1C1917] truncate max-w-full">
                    {isCheckInDay && (
                      <ArrowDownLeft size={14} className="text-[#14532D] shrink-0" />
                    )}
                    <span className="truncate">
                      {isCheckInDay ? `Giriş: ${staying.guestName}` : staying.guestName}
                    </span>
                  </div>

                  <div className="text-[11px] text-[#57534E] tabular-nums">
                    {formatTrRange(staying.checkIn, staying.checkOut)} ({nights} gece)
                    {staying.status === "HOLD" && staying.holdExpiresAt && (
                      <span className="ml-1.5 font-semibold text-[#92400E]">
                        · {formatIstanbulTime(staying.holdExpiresAt)}&apos;ye kadar
                      </span>
                    )}
                  </div>
                </div>

                <div className="text-right shrink-0 space-y-0.5 tabular-nums">
                  {staying.remainingAmountTry > 0 ? (
                    <>
                      <div className="text-[10px] font-semibold uppercase tracking-wide text-[#57534E]">
                        Kalan
                      </div>
                      <div className="text-sm font-bold text-[#1E40AF] whitespace-nowrap">
                        {formatTry(staying.remainingAmountTry)}
                      </div>
                    </>
                  ) : (
                    <div className="text-xs font-bold text-[#14532D] whitespace-nowrap">
                      Ödeme Tamam
                    </div>
                  )}
                </div>
              </button>
            </li>
          );
        })}
      </ul>
    </div>
  );
}
