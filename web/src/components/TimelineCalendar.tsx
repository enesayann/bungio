"use client";

import { ChevronLeft, ChevronRight, Plus, X } from "lucide-react";
import {
  dateSequence,
  diffDays,
  formatDayHeaderTr,
  getMonthOptions,
  isWeekend,
  monthStartYmd,
  parseYmd,
  todayIstanbul,
} from "@/lib/dates";
import { channelShortTr, shortGuestName, statusMarkerTr } from "@/lib/format";
import type { MoveOptionsResponse, Property, Reservation } from "@/lib/types";

interface TimelineCalendarProps {
  fromDate: string;
  dayCount: 14 | 30;
  density: "compact" | "comfortable";
  properties: Property[];
  reservations: Reservation[];
  selectedReservationId: string | null;
  moveContext: {
    reservation: Reservation;
    options: MoveOptionsResponse;
  } | null;
  onShiftWindow: (deltaDays: number) => void;
  onJumpDate: (ymd: string) => void;
  onChangeDayCount: (days: 14 | 30) => void;
  onChangeDensity: (d: "compact" | "comfortable") => void;
  onOpenNewReservation: () => void;
  onTapEmptyDay: (property: Property, day: string) => void;
  onTapReservation: (reservation: Reservation, property: Property) => void;
  onSelectMoveTarget: (targetPropertyId: string) => void;
  onCancelMoveMode: () => void;
}

export function TimelineCalendar({
  fromDate,
  dayCount,
  density,
  properties,
  reservations,
  selectedReservationId,
  moveContext,
  onShiftWindow,
  onJumpDate,
  onChangeDayCount,
  onChangeDensity,
  onOpenNewReservation,
  onTapEmptyDay,
  onTapReservation,
  onSelectMoveTarget,
  onCancelMoveMode,
}: TimelineCalendarProps) {
  const days = dateSequence(fromDate, dayCount);
  const today = todayIstanbul();
  const parsedFrom = parseYmd(fromDate);
  const monthOptions = getMonthOptions(parsedFrom.year, parsedFrom.month);
  const currentMonthValue = `${parsedFrom.year}-${String(parsedFrom.month).padStart(2, "0")}`;
  const eligibleIds = new Set(moveContext?.options.options.map((o) => o.propertyId) ?? []);

  const rowHeightClass = density === "compact" ? "h-[40px]" : "h-[52px]";
  const dayWidthClass =
    dayCount === 14
      ? "w-[56px] sm:w-[68px] shrink-0"
      : "w-[40px] sm:w-[44px] shrink-0";

  return (
    <section className="bg-white border border-[#e7e5e4] rounded-lg overflow-hidden">
      {/* Toolbar: Month/Year picker + 14g/30g + Density + New Reservation */}
      <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 border-b border-[#e7e5e4] bg-[#fafaf9]">
        <div className="flex items-center gap-1.5 flex-wrap">
          <button
            type="button"
            onClick={() => onShiftWindow(dayCount === 30 ? -14 : -7)}
            aria-label="Önceki dönem"
            className="min-w-[40px] min-h-[40px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4]"
          >
            <ChevronLeft size={16} />
          </button>

          <select
            aria-label="Ay ve yıl seç"
            value={currentMonthValue}
            onChange={(e) => {
              const [y, m] = e.target.value.split("-").map(Number);
              onJumpDate(monthStartYmd(y, m));
            }}
            className="min-h-[40px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-xs font-bold text-[#1c1917]"
          >
            {monthOptions.map((opt) => (
              <option key={opt.value} value={opt.value}>
                {opt.label}
              </option>
            ))}
          </select>

          <button
            type="button"
            onClick={() => onShiftWindow(dayCount === 30 ? 14 : 7)}
            aria-label="Sonraki dönem"
            className="min-w-[40px] min-h-[40px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4]"
          >
            <ChevronRight size={16} />
          </button>

          <button
            type="button"
            onClick={() => onJumpDate(today)}
            className="min-h-[40px] px-2.5 rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4] text-xs font-semibold text-[#1c1917]"
          >
            Bugün
          </button>

          <div className="inline-flex rounded-md border border-[#d6d3d1] overflow-hidden">
            <button
              type="button"
              onClick={() => onChangeDayCount(14)}
              className={`min-h-[40px] px-2.5 text-xs font-semibold ${
                dayCount === 14 ? "bg-[#1c1917] text-white" : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
              }`}
            >
              14g
            </button>
            <button
              type="button"
              onClick={() => onChangeDayCount(30)}
              className={`min-h-[40px] px-2.5 text-xs font-semibold border-l border-[#d6d3d1] ${
                dayCount === 30 ? "bg-[#1c1917] text-white" : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
              }`}
            >
              30g
            </button>
          </div>
        </div>

        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => onChangeDensity(density === "compact" ? "comfortable" : "compact")}
            className="hidden sm:inline-flex min-h-[40px] px-2.5 items-center rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4] text-xs font-semibold text-[#44403c]"
          >
            {density === "compact" ? "Rahat görünüm" : "Sıkışık (20 villa)"}
          </button>

          <button
            type="button"
            onClick={onOpenNewReservation}
            className="min-h-[40px] px-3 inline-flex items-center gap-1.5 rounded-md bg-[#14532d] hover:bg-[#166534] text-white text-xs font-bold"
          >
            <Plus size={15} />
            <span>Rezervasyon</span>
          </button>
        </div>
      </div>

      {/* Move mode banner */}
      {moveContext && (
        <div className="flex items-center justify-between gap-2 px-3 py-2 bg-green-50 border-b border-green-600">
          <p className="text-xs font-semibold text-green-900">
            Taşıma modu: Yeşil çerçeveli boşluğa dokunun ({moveContext.reservation.guestName}).
          </p>
          <button
            type="button"
            onClick={onCancelMoveMode}
            className="min-h-[40px] px-2.5 flex items-center gap-1 rounded-md border border-green-700 bg-white text-green-900 text-xs font-semibold shrink-0"
          >
            <X size={14} />
            <span>Vazgeç</span>
          </button>
        </div>
      )}

      {/* Gantt Grid */}
      {properties.length === 0 ? (
        <div className="px-4 py-12 text-center text-sm text-[#57534e]">
          Filtreye uyan aktif bungalov veya villa bulunamadı.
        </div>
      ) : (
        <div className="overflow-x-auto">
          <div className="w-max min-w-full flex flex-col">
            {/* Header Row */}
            <div className="flex border-b border-[#e7e5e4] bg-[#f5f5f4]">
              <div className="sticky left-0 z-30 w-[116px] min-w-[116px] sm:w-[172px] sm:min-w-[172px] bg-[#f5f5f4] border-r border-[#e7e5e4] px-2.5 py-2 flex items-center text-[11px] font-bold text-[#1c1917] shrink-0">
                Bungalov / Villa
              </div>
              <div className="flex">
                {days.map((day) => {
                  const hdr = formatDayHeaderTr(day);
                  const td = day === today;
                  const wk = isWeekend(day);
                  return (
                    <div
                      key={day}
                      className={`${dayWidthClass} border-r border-[#e7e5e4] px-0.5 py-1.5 text-center leading-tight ${
                        td
                          ? "bg-[#dcfce7] text-[#14532d]"
                          : wk
                            ? "bg-[#efece9] text-[#78350f]"
                            : "bg-[#f5f5f4] text-[#44403c]"
                      }`}
                    >
                      <div className="text-[10px] font-semibold opacity-80">{hdr.weekday}</div>
                      <div className="text-xs font-bold font-mono tabular-nums">{hdr.day}</div>
                      {dayCount === 14 && <div className="text-[9px] text-[#78716c]">{hdr.month}</div>}
                    </div>
                  );
                })}
              </div>
            </div>

            {/* Property Rows */}
            {properties.map((prop) => {
              const propRes = reservations.filter(
                (r) => r.propertyId === prop.id && r.status !== "CANCELLED" && r.status !== "EXPIRED"
              );
              const isMoveEligible = moveContext ? eligibleIds.has(prop.id) : false;
              const isMoveSource = moveContext ? prop.id === moveContext.reservation.propertyId : false;
              const dimRow = Boolean(moveContext && !isMoveEligible && !isMoveSource);

              // Compute target move bar position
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
                <div key={prop.id} className={`flex border-b border-[#e7e5e4] ${rowHeightClass}`}>
                  {/* Sticky solid left villa column — zero bleed-through */}
                  <div
                    className={`sticky left-0 z-20 w-[116px] min-w-[116px] sm:w-[172px] sm:min-w-[172px] border-r px-2.5 flex flex-col justify-center shrink-0 ${
                      isMoveEligible
                        ? "bg-green-50 border-green-600"
                        : dimRow
                          ? "bg-[#fafaf9] border-[#e7e5e4]"
                          : "bg-white border-[#e7e5e4]"
                    }`}
                  >
                    <div
                      className={`text-[11px] sm:text-xs font-bold leading-tight truncate ${
                        dimRow ? "text-[#a8a29e]" : "text-[#1c1917]"
                      }`}
                    >
                      {prop.name}
                    </div>
                    <div
                      className={`text-[9px] sm:text-[10px] truncate ${
                        dimRow ? "text-[#d6d3d1]" : "text-[#78716c]"
                      }`}
                    >
                      {prop.businessName} · {prop.maxGuests}k
                    </div>
                  </div>

                  {/* Relative day cells + continuous overlaid Gantt bars */}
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
                          } ${!moveContext ? "hover:bg-[#f0fdf4]" : ""}`}
                        />
                      );
                    })}

                    {/* Continuous half-day reservation bars */}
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
                          title={`${res.guestName} · ${statusMarkerTr(res.status)} (${res.checkIn} – ${res.checkOut})`}
                          style={{
                            left: `calc(${startPct}% + ${leftPad}px)`,
                            width: `calc(${widthPct}% - ${leftPad + rightPad}px)`,
                          }}
                          className={`absolute top-1.5 bottom-1.5 z-10 px-1.5 flex items-center justify-between gap-1 overflow-hidden whitespace-nowrap text-left transition-shadow ${
                            !clippedLeft ? "rounded-l-[5px]" : ""
                          } ${!clippedRight ? "rounded-r-[5px]" : ""} ${barStyle} ${
                            isSelected ? "ring-2 ring-[#1c1917] ring-offset-1" : "hover:brightness-95"
                          }`}
                        >
                          <span className="text-[10px] sm:text-[11px] font-bold truncate">
                            {shortGuestName(res.guestName)}
                          </span>
                          {dayCount === 14 && (
                            <span
                              className={`hidden sm:inline-block text-[9px] font-bold px-1 rounded-sm shrink-0 ${
                                res.status === "HOLD"
                                  ? "bg-[#ca8a04]/20 text-[#713f12]"
                                  : "bg-white/20 text-white"
                              }`}
                            >
                              {statusMarkerTr(res.status)} · {channelShortTr(res.channel)}
                            </span>
                          )}
                        </button>
                      );
                    })}

                    {/* Move target dashed green bar */}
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
                        className="absolute top-1 bottom-1 z-20 rounded-[5px] border-2 border-dashed border-green-600 bg-green-100 hover:bg-green-200 text-green-900 text-[10px] sm:text-[11px] font-bold flex items-center justify-center px-1 whitespace-nowrap overflow-hidden"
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

      {/* Compact Legend */}
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1 px-3 py-2 border-t border-[#e7e5e4] bg-[#fafaf9] text-[11px] text-[#57534e]">
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm border border-[#d6d3d1] bg-white inline-block" />
          Boş
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm border border-[#ca8a04] bg-[#fef08a] inline-block" />
          HOLD (Ops)
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm bg-[#dc2626] inline-block" />
          Kısmi Ödeme
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="w-3 h-3 rounded-sm bg-[#14532d] inline-block" />
          Tam Ödendi
        </span>
        <span className="ml-auto text-[10px] text-[#78716c]">
          Çıkış ve yeni giriş aynı gün · Yarı açık [giriş, çıkış)
        </span>
      </div>
    </section>
  );
}
