"use client";

import { ChevronLeft, ChevronRight, X } from "lucide-react";
import { dateSequence, formatDayHeaderTr, todayIstanbul } from "@/lib/dates";
import type { MoveOptionsResponse, Property, Reservation } from "@/lib/types";
import { DayCellLayers, getDayOccupancy } from "@/components/CalendarCellContent";

interface TimelineCalendarProps {
  fromDate: string;
  dayCount: number;
  properties: Property[];
  reservations: Reservation[];
  moveContext: {
    reservation: Reservation;
    options: MoveOptionsResponse;
  } | null;
  onShiftWindow: (deltaDays: number) => void;
  onJumpToday: () => void;
  onTapEmptyDay: (property: Property, day: string) => void;
  onTapReservation: (reservation: Reservation, property: Property) => void;
  onSelectMoveTarget: (targetPropertyId: string) => void;
  onCancelMoveMode: () => void;
}

export function TimelineCalendar({
  fromDate,
  dayCount,
  properties,
  reservations,
  moveContext,
  onShiftWindow,
  onJumpToday,
  onTapEmptyDay,
  onTapReservation,
  onSelectMoveTarget,
  onCancelMoveMode,
}: TimelineCalendarProps) {
  const days = dateSequence(fromDate, dayCount);
  const today = todayIstanbul();
  const eligibleIds = new Set(moveContext?.options.options.map((o) => o.propertyId) ?? []);

  return (
    <section className="bg-white border border-[#e7e5e4] rounded-lg overflow-hidden">
      {/* Date window controls */}
      <div className="flex items-center justify-between gap-2 px-3 py-2 border-b border-[#e7e5e4] bg-[#fafaf9]">
        <button
          type="button"
          onClick={() => onShiftWindow(-7)}
          aria-label="Önceki hafta"
          className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4]"
        >
          <ChevronLeft size={18} />
        </button>

        <button
          type="button"
          onClick={onJumpToday}
          className="min-h-[44px] px-3 rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4] text-xs font-semibold text-[#1c1917]"
        >
          Bugün ({formatDayHeaderTr(fromDate).day} {formatDayHeaderTr(fromDate).month} –{" "}
          {formatDayHeaderTr(days[days.length - 1]).day} {formatDayHeaderTr(days[days.length - 1]).month})
        </button>

        <button
          type="button"
          onClick={() => onShiftWindow(7)}
          aria-label="Sonraki hafta"
          className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4]"
        >
          <ChevronRight size={18} />
        </button>
      </div>

      {/* Move mode instruction banner */}
      {moveContext && (
        <div className="flex items-center justify-between gap-2 px-3 py-2 bg-green-50 border-b border-green-600">
          <p className="text-xs font-semibold text-green-900">
            Taşıma modu: Yeşil çerçeveli boşluğa dokunun ({moveContext.reservation.guestName}).
          </p>
          <button
            type="button"
            onClick={onCancelMoveMode}
            className="min-h-[44px] px-2.5 flex items-center gap-1 rounded-md border border-green-700 bg-white text-green-900 text-xs font-semibold shrink-0"
          >
            <X size={14} />
            <span>Vazgeç</span>
          </button>
        </div>
      )}

      {/* Legend */}
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1 px-3 py-2 border-b border-[#e7e5e4] text-[11px] text-[#57534e]">
        <span className="inline-flex items-center gap-1">
          <span className="w-3 h-3 rounded-sm border border-[#d6d3d1] bg-white inline-block" />
          Boş
        </span>
        <span className="inline-flex items-center gap-1">
          <span className="w-3 h-3 rounded-sm border border-[#ca8a04] bg-[#fef08a] inline-block" />
          HOLD (Ops)
        </span>
        <span className="inline-flex items-center gap-1">
          <span className="w-3 h-3 rounded-sm border border-[#b91c1c] bg-[#dc2626] inline-block" />
          Dolu (Kısmi / Tam)
        </span>
        <span className="inline-flex items-center gap-1">
          <span className="w-3 h-3 rounded-sm border border-[#d6d3d1] flex overflow-hidden">
            <span className="w-1/2 h-full bg-[#dc2626]" />
            <span className="w-1/2 h-full bg-white" />
          </span>
          Çıkış günü
        </span>
      </div>

      {/* Scrollable timeline table with sticky left property column */}
      {properties.length === 0 ? (
        <div className="px-4 py-10 text-center text-sm text-[#57534e]">
          Bu işletmede henüz aktif bungalov veya villa yok. &ldquo;İşletme ekle&rdquo; bölümünden ekleyebilirsiniz.
        </div>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-max min-w-full border-separate border-spacing-0 table-fixed">
            <thead>
              <tr>
                <th className="sticky left-0 z-30 w-[112px] min-w-[112px] max-w-[112px] sm:w-[164px] sm:min-w-[164px] sm:max-w-[164px] bg-[#f5f5f4] border-b border-r border-[#e7e5e4] px-2 py-2 text-left text-[11px] font-bold text-[#1c1917]">
                  Bungalov / Villa
                </th>
                {days.map((day) => {
                  const hdr = formatDayHeaderTr(day);
                  const isToday = day === today;
                  return (
                    <th
                      key={day}
                      className={`w-[58px] sm:w-[68px] border-b border-r border-[#e7e5e4] px-1 py-1.5 text-center ${
                        isToday ? "bg-[#f0fdf4] text-[#14532d]" : "bg-[#f5f5f4] text-[#1c1917]"
                      }`}
                    >
                      <div className="text-[10px] font-medium opacity-80">{hdr.weekday}</div>
                      <div className="text-xs font-bold font-mono tabular-nums">{hdr.day}</div>
                      <div className="text-[9px] text-[#57534e]">{hdr.month}</div>
                    </th>
                  );
                })}
              </tr>
            </thead>
            <tbody>
              {properties.map((prop) => {
                const propRes = reservations.filter((r) => r.propertyId === prop.id);
                const isMoveEligible = moveContext ? eligibleIds.has(prop.id) : false;
                const isMoveSource = moveContext ? prop.id === moveContext.reservation.propertyId : false;
                const dimRow = Boolean(moveContext && !isMoveEligible && !isMoveSource);

                return (
                  <tr key={prop.id} className={dimRow ? "bg-white" : ""}>
                    <td
                      className={`sticky left-0 z-20 w-[112px] min-w-[112px] max-w-[112px] sm:w-[164px] sm:min-w-[164px] sm:max-w-[164px] border-b border-r px-2 py-2 align-middle ${
                        isMoveEligible
                          ? "bg-green-50 border-green-600"
                          : dimRow
                            ? "bg-[#fafaf9] border-[#e7e5e4] text-[#a8a29e]"
                            : "bg-white border-[#e7e5e4]"
                      }`}
                    >
                      <div className={`text-[11px] sm:text-xs font-bold leading-snug truncate ${dimRow ? "text-[#a8a29e]" : "text-[#1c1917]"}`}>
                        {prop.name}
                      </div>
                      <div className={`text-[10px] truncate ${dimRow ? "text-[#d6d3d1]" : "text-[#57534e]"}`}>{prop.businessName}</div>
                    </td>

                    {days.map((day) => {
                      const occ = getDayOccupancy(propRes, day);
                      const inMoveRange = Boolean(
                        moveContext &&
                          day >= moveContext.reservation.checkIn &&
                          day < moveContext.reservation.checkOut
                      );
                      const isTargetSlot = isMoveEligible && inMoveRange;

                      return (
                        <td
                          key={day}
                          className={`relative z-0 w-[58px] min-w-[58px] sm:w-[68px] sm:min-w-[68px] h-[54px] p-0 border-b border-r align-stretch ${
                            dimRow ? "opacity-40" : ""
                          } ${
                            isTargetSlot
                              ? "border-2 border-green-600 bg-green-50"
                              : "border-[#e7e5e4]"
                          }`}
                        >
                          <button
                            type="button"
                            onClick={() => {
                              if (moveContext) {
                                if (isMoveEligible && inMoveRange) {
                                  onSelectMoveTarget(prop.id);
                                }
                                return;
                              }
                              if (occ.staying) {
                                onTapReservation(occ.staying, prop);
                              } else {
                                onTapEmptyDay(prop, day);
                              }
                            }}
                            aria-label={`${prop.name} ${day}`}
                            className={`w-full h-full min-h-[48px] text-left focus:outline-none focus:ring-2 focus:ring-inset focus:ring-[#14532d] ${
                              isTargetSlot ? "bg-green-50 hover:bg-green-100" : ""
                            }`}
                          >
                            {isTargetSlot ? (
                              <div className="w-full h-full flex items-center justify-center text-[10px] font-bold text-green-800 px-1 text-center leading-tight">
                                Buraya taşı
                              </div>
                            ) : (
                              <DayCellLayers occupancy={occ} compact />
                            )}
                          </button>
                        </td>
                      );
                    })}
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
