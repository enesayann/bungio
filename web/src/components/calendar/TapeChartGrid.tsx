"use client";

import { ChevronLeft, ChevronRight } from "lucide-react";
import {
  dateSequence,
  diffDays,
  formatDayHeaderTr,
  formatMonthShortYearTr,
  isWeekend,
  todayIstanbul,
} from "@/lib/dates";
import { shortGuestName } from "@/lib/format";
import { RESERVATION_STATUS_STYLES } from "@/lib/status";
import { cn } from "@/lib/utils";
import type { HousekeepingStatus, Property, PropertyBlock, Reservation } from "@/lib/types";

interface TapeChartGridProps {
  fromDate: string;
  dayCount: 7 | 14;
  properties: Property[];
  reservations: Reservation[];
  blocks?: PropertyBlock[];
  onShiftWindow: (deltaDays: number) => void;
  onJumpToday: () => void;
  onTapEmptyCell: (property: Property, day: string) => void;
  onTapReservation: (reservation: Reservation, property: Property) => void;
  onTapBlock?: (block: PropertyBlock, property: Property) => void;
  onHousekeepingChange?: (property: Property, next: HousekeepingStatus) => void;
}

const HK_META: Record<HousekeepingStatus, { label: string; dot: string; next: HousekeepingStatus }> = {
  READY: { label: "Girişe Hazır", dot: "bg-[#14532D]", next: "NEEDS_CLEANING" },
  NEEDS_CLEANING: { label: "Temizlik Bekliyor", dot: "bg-[#DC2626]", next: "IN_PROGRESS" },
  IN_PROGRESS: { label: "Temizleniyor", dot: "bg-[#D97706]", next: "READY" },
};

/**
 * Custom CSS Grid Tape Chart (zero paid calendar libraries, zero drag-and-drop).
 * - Diagonal turnover clip-path visually separates same-day checkout and check-in.
 * - Mobile displays 7 scrollable columns; Desktop displays 14 columns.
 */
export function TapeChartGrid({
  fromDate,
  dayCount,
  properties,
  reservations,
  blocks = [],
  onShiftWindow,
  onJumpToday,
  onTapEmptyCell,
  onTapReservation,
  onTapBlock,
  onHousekeepingChange,
}: TapeChartGridProps) {
  const days = dateSequence(fromDate, dayCount);
  const today = todayIstanbul();
  const isMobileWindow = dayCount === 7;
  const stickyWidth = isMobileWindow ? 108 : 176;
  const minDayWidth = isMobileWindow ? 56 : 60;

  const gridTemplateColumns = `${stickyWidth}px repeat(${dayCount}, minmax(${minDayWidth}px, 1fr))`;

  return (
    <section className="bg-white border border-[#E7E5E4] rounded-xl overflow-hidden">
      {/* Compact Window Toolbar */}
      <div className="flex items-center justify-between gap-2 px-3 py-2 border-b border-[#E7E5E4] bg-[#FAFAF9]">
        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => onShiftWindow(-dayCount)}
            aria-label="Önceki dönem"
            className="w-9 h-9 flex items-center justify-center rounded-lg border border-[#D6D3D1] bg-white text-[#1C1917] hover:bg-[#F5F5F4] cursor-pointer"
          >
            <ChevronLeft size={16} />
          </button>
          <span className="text-sm font-bold text-[#1C1917] px-1 tabular-nums">
            {formatMonthShortYearTr(fromDate)}
          </span>
          <button
            type="button"
            onClick={() => onShiftWindow(dayCount)}
            aria-label="Sonraki dönem"
            className="w-9 h-9 flex items-center justify-center rounded-lg border border-[#D6D3D1] bg-white text-[#1C1917] hover:bg-[#F5F5F4] cursor-pointer"
          >
            <ChevronRight size={16} />
          </button>
        </div>

        <button
          type="button"
          onClick={onJumpToday}
          className="min-h-[36px] px-3 rounded-lg border border-[#D6D3D1] bg-white text-xs font-semibold text-[#1C1917] hover:bg-[#F5F5F4] cursor-pointer"
        >
          Bugün
        </button>
      </div>

      {/* Scrollable CSS Grid */}
      <div className="overflow-x-auto">
        <div
          className="grid"
          style={{
            gridTemplateColumns,
            minWidth: stickyWidth + dayCount * minDayWidth,
          }}
        >
          {/* Sticky Header Corner */}
          <div className="sticky left-0 z-30 bg-[#F5F5F4] border-b border-r border-[#E7E5E4] px-2.5 py-2 flex items-center text-[11px] font-bold text-[#1C1917]">
            Villa / Bungalov
          </div>

          {/* Day Header Cells */}
          {days.map((day) => {
            const hdr = formatDayHeaderTr(day);
            const isTd = day === today;
            const wk = isWeekend(day);
            return (
              <div
                key={`hdr-${day}`}
                className={cn(
                  "border-b border-r border-[#E7E5E4] px-1 py-1.5 text-center leading-tight",
                  isTd
                    ? "bg-[#DCFCE7] text-[#14532D]"
                    : wk
                      ? "bg-[#EFECE9] text-[#78350F]"
                      : "bg-[#F5F5F4] text-[#57534E]"
                )}
              >
                <div className="text-[10px] font-semibold uppercase tracking-wide">{hdr.weekday}</div>
                <div className="text-xs font-bold tabular-nums mt-0.5">{hdr.day}</div>
              </div>
            );
          })}

          {/* Property Rows */}
          {properties.map((prop) => {
            // Hide CANCELLED and EXPIRED on calendar
            const propRes = reservations.filter(
              (r) =>
                r.propertyId === prop.id &&
                r.status !== "CANCELLED" &&
                r.status !== "EXPIRED"
            );
            const propBlocks = blocks.filter((b) => b.propertyId === prop.id);
            const hkStatus: HousekeepingStatus = prop.housekeepingStatus ?? "READY";
            const hk = HK_META[hkStatus];

            return (
              <div key={prop.id} className="contents">
                {/* Sticky Villa Name Column */}
                <div className="sticky left-0 z-20 bg-white border-b border-r border-[#E7E5E4] px-2.5 py-2 h-[54px] flex flex-col justify-center">
                  <div className="text-xs font-bold text-[#1C1917] leading-tight truncate">
                    {prop.name}
                  </div>
                  <div className="flex items-center justify-between gap-1 text-[10px] text-[#57534E] tabular-nums truncate mt-0.5">
                    <span className="truncate">
                      {prop.active ? `${prop.maxGuests} kişi` : `Pasif · ${prop.maxGuests} kişi`}
                    </span>
                    {onHousekeepingChange && prop.active && (
                      <button
                        type="button"
                        onClick={() => onHousekeepingChange(prop, hk.next)}
                        title={`${hk.label} (değiştirmek için tıkla)`}
                        className="inline-flex items-center gap-1 rounded px-1 py-0.5 hover:bg-[#F5F5F4] text-[9px] font-semibold text-[#57534E] shrink-0 cursor-pointer"
                      >
                        <span className={cn("w-1.5 h-1.5 rounded-full shrink-0", hk.dot)} />
                        <span>{hkStatus === "READY" ? "Hazır" : hkStatus === "NEEDS_CLEANING" ? "Kirli" : "Temizl."}</span>
                      </button>
                    )}
                  </div>
                </div>

                {/* Spanning Track for Day Cells + Overlaid Turnover Bars */}
                <div
                  className="relative grid border-b border-[#E7E5E4] h-[54px] overflow-hidden"
                  style={{
                    gridColumn: `2 / span ${dayCount}`,
                    gridTemplateColumns: `repeat(${dayCount}, minmax(0, 1fr))`,
                  }}
                >
                  {days.map((day) => {
                    const isTd = day === today;
                    const isPast = day < today;
                    const isDisabled = isPast || !prop.active;
                    const wk = isWeekend(day);
                    return (
                      <button
                        key={`${prop.id}-${day}`}
                        type="button"
                        disabled={isDisabled}
                        onClick={() => onTapEmptyCell(prop, day)}
                        aria-label={`${prop.name} ${day} ${!prop.active ? "pasif" : isPast ? "geçmiş" : "boş"}`}
                        className={cn(
                          "h-full border-r border-[#F0EEEB] transition-colors focus:outline-none focus:ring-1 focus:ring-inset focus:ring-[#14532D]",
                          isDisabled
                            ? "bg-[#F5F5F4]/80 cursor-default"
                            : isTd
                              ? "bg-[#F0FDF4] hover:bg-[#DCFCE7]/50 cursor-pointer"
                              : wk
                                ? "bg-[#FAF9F6] hover:bg-[#DCFCE7]/50 cursor-pointer"
                                : "bg-white hover:bg-[#DCFCE7]/50 cursor-pointer"
                        )}
                      />
                    );
                  })}

                  {/* Diagonal clip-path reservation bars starting mid-day of check-in and ending mid-day of check-out */}
                  {propRes.map((res) => {
                    const sIdx = diffDays(fromDate, res.checkIn);
                    const eIdx = diffDays(fromDate, res.checkOut);
                    const rawStart = sIdx + 0.5;
                    const rawEnd = eIdx + 0.5;
                    const clampedStart = Math.max(0, rawStart);
                    const clampedEnd = Math.min(dayCount, rawEnd);
                    if (clampedEnd <= clampedStart) return null;

                    const clippedLeft = rawStart < 0;
                    const clippedRight = rawEnd > dayCount;
                    const leftPct = (clampedStart / dayCount) * 100;
                    const widthPct = ((clampedEnd - clampedStart) / dayCount) * 100;
                    const statusStyle = RESERVATION_STATUS_STYLES[res.status];

                    // Diagonal slanted cut on unclipped turnover edges
                    const topLeft = clippedLeft ? "0" : "8px";
                    const topRight = "100%";
                    const bottomRight = clippedRight ? "100%" : "calc(100% - 8px)";
                    const bottomLeft = "0";
                    const clipPath = `polygon(${topLeft} 0, ${topRight} 0, ${bottomRight} 100%, ${bottomLeft} 100%)`;

                    return (
                      <button
                        key={res.id}
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          onTapReservation(res, prop);
                        }}
                        title={`${res.guestName} · ${statusStyle.shortLabel} (${res.checkIn} – ${res.checkOut})`}
                        style={{
                          left: `${leftPct}%`,
                          width: `${widthPct}%`,
                          clipPath,
                        }}
                        className={cn(
                          "absolute top-2 bottom-2 z-10 flex items-center justify-between gap-1 overflow-hidden whitespace-nowrap text-left cursor-pointer hover:brightness-95 transition-[filter]",
                          clippedLeft ? "pl-1.5" : "pl-3",
                          clippedRight ? "pr-1.5" : "pr-3",
                          statusStyle.barClassName
                        )}
                      >
                        <span className="text-[11px] font-bold truncate">
                          {shortGuestName(res.guestName)}
                        </span>
                        {!isMobileWindow && (
                          <span className="text-[10px] font-semibold opacity-80 shrink-0 tabular-nums">
                            {statusStyle.shortLabel}
                          </span>
                        )}
                      </button>
                    );
                  })}

                  {/* Manual & iCal Block Bars */}
                  {propBlocks.map((blk) => {
                    const sIdx = diffDays(fromDate, blk.startDate);
                    const eIdx = diffDays(fromDate, blk.endDate);
                    const rawStart = sIdx + 0.5;
                    const rawEnd = eIdx + 0.5;
                    const clampedStart = Math.max(0, rawStart);
                    const clampedEnd = Math.min(dayCount, rawEnd);
                    if (clampedEnd <= clampedStart) return null;

                    const clippedLeft = rawStart < 0;
                    const clippedRight = rawEnd > dayCount;
                    const leftPct = (clampedStart / dayCount) * 100;
                    const widthPct = ((clampedEnd - clampedStart) / dayCount) * 100;
                    const topLeft = clippedLeft ? "0" : "8px";
                    const bottomRight = clippedRight ? "100%" : "calc(100% - 8px)";
                    const clipPath = `polygon(${topLeft} 0, 100% 0, ${bottomRight} 100%, 0 100%)`;
                    const isIcal = blk.source === "ICAL";

                    return (
                      <button
                        key={`blk-${blk.id}`}
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          onTapBlock?.(blk, prop);
                        }}
                        title={`${isIcal ? "Dış Takvim" : "Kapalı"}: ${blk.reason} (${blk.startDate} – ${blk.endDate})`}
                        style={{
                          left: `${leftPct}%`,
                          width: `${widthPct}%`,
                          clipPath,
                        }}
                        className={cn(
                          "absolute top-2 bottom-2 z-10 flex items-center justify-between gap-1 overflow-hidden whitespace-nowrap text-left cursor-pointer hover:brightness-95 transition-[filter]",
                          clippedLeft ? "pl-1.5" : "pl-3",
                          clippedRight ? "pr-1.5" : "pr-3",
                          isIcal
                            ? "bg-[#F3E8FF] text-[#6B21A8] border border-dashed border-[#A855F7]"
                            : "bg-[#E7E5E4] text-[#44403C] border border-[#A8A29E]"
                        )}
                      >
                        <span className="text-[11px] font-bold truncate">
                          {isIcal ? "Dış Takvim" : `Kapalı · ${blk.reason}`}
                        </span>
                      </button>
                    );
                  })}
                </div>
              </div>
            );
          })}
        </div>
      </div>

      {/* Minimal Status Legend */}
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1.5 px-3 py-2 border-t border-[#E7E5E4] bg-[#FAFAF9] text-[11px] text-[#57534E]">
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm bg-[#FEF3C7] border border-[#F59E0B] inline-block" />
          Ön Rezervasyon
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm bg-[#DBEAFE] border border-[#93C5FD] inline-block" />
          Onaylı
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm bg-[#DCFCE7] border border-[#86EFAC] inline-block" />
          Tam Ödendi
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm bg-[#E7E5E4] border border-[#A8A29E] inline-block" />
          Kapalı
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm bg-[#F3E8FF] border border-dashed border-[#A855F7] inline-block" />
          Dış Takvim
        </span>
        <span className="ml-auto text-[10px] text-[#78716C]">
          Çıkış ve giriş aynı gün çapraz ayrılır
        </span>
      </div>
    </section>
  );
}
