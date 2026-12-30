"use client";

import { RotateCcw, X } from "lucide-react";
import { dateSequence, diffDays, formatDayHeaderTr, isWeekend, todayIstanbul } from "@/lib/dates";
import { shortGuestName, statusMarkerTr } from "@/lib/format";
import type { MoveContext } from "@/hooks/useOperatorCalendar";
import type { Property, Reservation } from "@/lib/types";

interface MobileTimelineCalendarProps {
  fromDate: string;
  dayCount: 14 | 30;
  properties: Property[];
  totalProperties: number;
  activeFilterCount: number;
  reservations: Reservation[];
  selectedReservationId: string | null;
  moveContext: MoveContext | null;
  onClearFilters: () => void;
  onTapEmptyDay: (property: Property, day: string) => void;
  onTapReservation: (reservation: Reservation, property: Property) => void;
  onSelectMoveTarget: (targetPropertyId: string) => void;
  onCancelMoveMode: () => void;
}

export function MobileTimelineCalendar({
  fromDate,
  dayCount,
  properties,
  totalProperties,
  activeFilterCount,
  reservations,
  selectedReservationId,
  moveContext,
  onClearFilters,
  onTapEmptyDay,
  onTapReservation,
  onSelectMoveTarget,
  onCancelMoveMode,
}: MobileTimelineCalendarProps) {
  const days = dateSequence(fromDate, dayCount);
  const today = todayIstanbul();
  const eligibleIds = new Set(moveContext?.options.options.map((o) => o.propertyId) ?? []);
  const dayWidthClass = dayCount === 14 ? "w-[46px] shrink-0" : "w-[34px] shrink-0";

  return (
    <section className="bg-white border border-[#e7e5e4] rounded-lg overflow-hidden">
      {/* Subtle 1-line active filter summary ONLY when filtered */}
      {!moveContext && activeFilterCount > 0 && (
        <div className="flex items-center justify-between gap-2 px-2.5 py-1.5 bg-[#f0fdf4] border-b border-[#bbf7d0] text-[11px]">
          <span className="font-semibold text-[#14532d] font-mono tabular-nums">
            {properties.length} / {totalProperties} tesis ({activeFilterCount} filtre)
          </span>
          <button
            type="button"
            onClick={onClearFilters}
            className="inline-flex items-center gap-1 font-bold text-[#14532d] px-1.5 py-0.5 rounded-sm bg-white border border-[#bbf7d0]"
          >
            <RotateCcw size={11} />
            <span>Temizle</span>
          </button>
        </div>
      )}

      {/* Move mode banner */}
      {moveContext && (
        <div className="flex items-center justify-between gap-2 px-2.5 py-2 bg-green-50 border-b border-green-600">
          <p className="text-[11px] font-semibold text-green-900 leading-tight">
            Taşıma modu: Yeşil boşluğa dokunun ({shortGuestName(moveContext.reservation.guestName)}).
          </p>
          <button
            type="button"
            onClick={onCancelMoveMode}
            className="min-h-[34px] px-2 flex items-center gap-1 rounded-md border border-green-700 bg-white text-green-900 text-[11px] font-semibold shrink-0"
          >
            <X size={13} />
            <span>Vazgeç</span>
          </button>
        </div>
      )}

      {/* Compact Mobile Gantt Grid */}
      {properties.length === 0 ? (
        <div className="px-4 py-10 text-center text-xs text-[#57534e] space-y-2">
          <p>Filtreye uyan aktif bungalov veya villa bulunamadı.</p>
          {activeFilterCount > 0 && (
            <button
              type="button"
              onClick={onClearFilters}
              className="px-3 py-1.5 rounded-md border border-[#d6d3d1] bg-white text-[#1c1917] font-semibold"
            >
              Filtreleri temizle
            </button>
          )}
        </div>
      ) : (
        <div className="overflow-x-auto">
          <div className="w-max min-w-full flex flex-col">
            {/* Header Row */}
            <div className="flex border-b border-[#e7e5e4] bg-[#f5f5f4]">
              <div className="sticky left-0 z-30 w-[100px] min-w-[100px] bg-[#f5f5f4] border-r border-[#e7e5e4] px-2 py-1.5 flex items-center text-[10px] font-bold text-[#1c1917] shrink-0">
                Tesis
              </div>
              <div className="flex">
                {days.map((day) => {
                  const hdr = formatDayHeaderTr(day);
                  const td = day === today;
                  const wk = isWeekend(day);
                  return (
                    <div
                      key={day}
                      className={`${dayWidthClass} border-r border-[#e7e5e4] px-0.5 py-1 text-center leading-tight ${
                        td
                          ? "bg-[#dcfce7] text-[#14532d]"
                          : wk
                            ? "bg-[#efece9] text-[#78350f]"
                            : "bg-[#f5f5f4] text-[#44403c]"
                      }`}
                    >
                      <div className="text-[9px] font-semibold opacity-80">{hdr.weekday}</div>
                      <div className="text-[11px] font-bold font-mono tabular-nums">{hdr.day}</div>
                    </div>
                  );
                })}
              </div>
            </div>

            {/* Villa Rows */}
            {properties.map((prop) => {
              const propRes = reservations.filter(
                (r) => r.propertyId === prop.id && r.status !== "CANCELLED" && r.status !== "EXPIRED"
              );
              const isMoveEligible = moveContext ? eligibleIds.has(prop.id) : false;
              const isMoveSource = moveContext ? prop.id === moveContext.reservation.propertyId : false;
              const dimRow = Boolean(moveContext && !isMoveEligible && !isMoveSource);

              const moveTargetBar = (() => {
                if (!moveContext || !isMoveEligible) return null;
                const sIdx = diffDays(fromDate, moveContext.reservation.checkIn);
                const eIdx = diffDays(fromDate, moveContext.reservation.checkOut);
                const rawStart = sIdx + 0.5;
                const rawEnd = eIdx + 0.5;
                const cStart = Math.max(0, rawStart);
                const cEnd = Math.min(dayCount, rawEnd);
                if (cEnd <= cStart) return null;
                return {
                  leftPct: (cStart / dayCount) * 100,
                  widthPct: ((cEnd - cStart) / dayCount) * 100,
                };
              })();

              return (
                <div key={prop.id} className="flex border-b border-[#e7e5e4] h-[40px]">
                  {/* Narrow opaque sticky left column (100px) — zero bleed-through */}
                  <div
                    className={`sticky left-0 z-20 w-[100px] min-w-[100px] border-r px-2 flex flex-col justify-center shrink-0 ${
                      isMoveEligible
                        ? "bg-green-50 border-green-600"
                        : dimRow
                          ? "bg-[#fafaf9] border-[#e7e5e4]"
                          : "bg-white border-[#e7e5e4]"
                    }`}
                  >
                    <div
                      className={`text-[11px] font-bold leading-tight truncate ${
                        dimRow ? "text-[#a8a29e]" : "text-[#1c1917]"
                      }`}
                    >
                      {prop.name}
                    </div>
                    <div
                      className={`text-[9px] leading-tight truncate ${
                        dimRow ? "text-[#d6d3d1]" : "text-[#78716c]"
                      }`}
                    >
                      {prop.maxGuests} kişi
                    </div>
                  </div>

                  {/* Relative day cells + continuous short-name-only Gantt bars */}
                  <div className={`relative flex overflow-hidden ${dimRow ? "opacity-35" : ""}`}>
                    {days.map((day) => {
                      const wk = isWeekend(day);
                      const td = day === today;
                      return (
                        <button
                          key={day}
                          type="button"
                          onClick={() => {
                            if (moveContext) return;
                            onTapEmptyDay(prop, day);
                          }}
                          aria-label={`${prop.name} ${day} boş`}
                          className={`${dayWidthClass} h-full border-r border-[#f0eeeb] focus:outline-none focus:ring-1 focus:ring-inset focus:ring-[#14532d] ${
                            td ? "bg-[#f0fdf4]/70" : wk ? "bg-[#faf9f6]" : "bg-white"
                          }`}
                        />
                      );
                    })}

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
                      const leftPad = clippedLeft ? 0 : 2;
                      const rightPad = clippedRight ? 0 : 2;
                      const startPct = (clampedStart / dayCount) * 100;
                      const widthPct = ((clampedEnd - clampedStart) / dayCount) * 100;
                      const isSelected = selectedReservationId === res.id;

                      const barStyle =
                        res.status === "HOLD"
                          ? "bg-[#fef08a] border border-[#ca8a04] text-[#713f12]"
                          : res.status === "PAID_IN_FULL"
                            ? "bg-[#14532d] text-white"
                            : "bg-[#dc2626] text-white";

                      return (
                        <button
                          key={res.id}
                          type="button"
                          onClick={(e) => {
                            e.stopPropagation();
                            if (moveContext) return;
                            onTapReservation(res, prop);
                          }}
                          title={`${res.guestName} · ${statusMarkerTr(res.status)}`}
                          style={{
                            left: `calc(${startPct}% + ${leftPad}px)`,
                            width: `calc(${widthPct}% - ${leftPad + rightPad}px)`,
                          }}
                          className={`absolute top-1.5 bottom-1.5 z-10 px-1.5 flex items-center overflow-hidden whitespace-nowrap text-left ${
                            !clippedLeft ? "rounded-l-[5px]" : ""
                          } ${!clippedRight ? "rounded-r-[5px]" : ""} ${barStyle} ${
                            isSelected ? "ring-2 ring-[#1c1917] ring-offset-1" : ""
                          }`}
                        >
                          <span className="text-[10px] font-bold truncate">
                            {shortGuestName(res.guestName)}
                          </span>
                        </button>
                      );
                    })}

                    {moveTargetBar && (
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          onSelectMoveTarget(prop.id);
                        }}
                        style={{
                          left: `calc(${moveTargetBar.leftPct}% + 2px)`,
                          width: `calc(${moveTargetBar.widthPct}% - 4px)`,
                        }}
                        className="absolute top-1 bottom-1 z-20 rounded-[5px] border-2 border-dashed border-green-600 bg-green-100 text-green-900 text-[10px] font-bold flex items-center justify-center px-1 whitespace-nowrap overflow-hidden"
                      >
                        Buraya taşı
                      </button>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      )}

      {/* Minimal 1-line Legend */}
      <div className="flex items-center justify-between gap-2 px-2.5 py-1.5 border-t border-[#e7e5e4] bg-[#fafaf9] text-[10px] text-[#57534e]">
        <span className="inline-flex items-center gap-1">
          <span className="w-2.5 h-2.5 rounded-sm border border-[#d6d3d1] bg-white inline-block" />
          Boş
        </span>
        <span className="inline-flex items-center gap-1">
          <span className="w-2.5 h-2.5 rounded-sm border border-[#ca8a04] bg-[#fef08a] inline-block" />
          HOLD
        </span>
        <span className="inline-flex items-center gap-1">
          <span className="w-2.5 h-2.5 rounded-sm bg-[#dc2626] inline-block" />
          Kısmi
        </span>
        <span className="inline-flex items-center gap-1">
          <span className="w-2.5 h-2.5 rounded-sm bg-[#14532d] inline-block" />
          Tam
        </span>
      </div>
    </section>
  );
}
