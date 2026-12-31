"use client";

import { ChevronLeft, ChevronRight } from "lucide-react";
import {
  diffDays,
  formatMonthTitleTr,
  formatTrRange,
  getMonthGrid,
  monthEndExclusiveYmd,
  monthStartYmd,
  todayIstanbul,
} from "@/lib/dates";
import { formatTry } from "@/lib/format";
import { RESERVATION_STATUS_STYLES } from "@/lib/status";
import { Badge } from "@/components/ui/badge";
import { cn } from "@/lib/utils";
import type { Property, PropertyBlock, Reservation } from "@/lib/types";

const WEEKDAYS = ["Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz"];

const DAY_BG: Record<string, string> = {
  HOLD: "bg-[#FEF3C7] text-[#92400E] border-[#F59E0B]/60",
  CONFIRMED: "bg-[#DBEAFE] text-[#1E40AF] border-[#93C5FD]",
  PAID_IN_FULL: "bg-[#DCFCE7] text-[#14532D] border-[#86EFAC]",
};

const DEPARTING_FILL: Record<string, string> = {
  HOLD: "#FEF3C7",
  CONFIRMED: "#DBEAFE",
  PAID_IN_FULL: "#DCFCE7",
};

interface MobileMonthlyViewProps {
  year: number;
  month: number;
  properties: Property[];
  selectedPropertyId: string;
  reservations: Reservation[];
  blocks?: PropertyBlock[];
  onSelectProperty: (id: string) => void;
  onShiftMonth: (delta: number) => void;
  onOpenQuickHold: (property: Property, day: string, suggestedCheckOut?: string) => void;
  onOpenReservation: (reservation: Reservation, property: Property) => void;
  onTapBlock?: (block: PropertyBlock, property: Property) => void;
}

export function MobileMonthlyView({
  year,
  month,
  properties,
  selectedPropertyId,
  reservations,
  blocks = [],
  onSelectProperty,
  onShiftMonth,
  onOpenQuickHold,
  onOpenReservation,
  onTapBlock,
}: MobileMonthlyViewProps) {
  const activeProp = properties.find((p) => p.id === selectedPropertyId) ?? properties[0] ?? null;
  const grid = getMonthGrid(year, month);
  const today = todayIstanbul();
  const monthStart = monthStartYmd(year, month);
  const monthEnd = monthEndExclusiveYmd(year, month);

  const gridReservations = activeProp
    ? reservations
        .filter(
          (r) =>
            r.propertyId === activeProp.id &&
            r.status !== "CANCELLED" &&
            r.status !== "EXPIRED" &&
            r.checkOut >= monthStart &&
            r.checkIn < monthEnd
        )
        .sort((a, b) => a.checkIn.localeCompare(b.checkIn))
    : [];

  const monthStays = gridReservations.filter((r) => r.checkOut > monthStart);
  const gridBlocks = activeProp
    ? blocks
        .filter(
          (b) =>
            b.propertyId === activeProp.id &&
            b.endDate > monthStart &&
            b.startDate < monthEnd
        )
        .sort((a, b) => a.startDate.localeCompare(b.startDate))
    : [];

  return (
    <div className="space-y-3">
      {/* Property Selector Pills */}
      <div className="flex items-center gap-1.5 overflow-x-auto pb-0.5">
        {properties.map((p) => {
          const active = activeProp?.id === p.id;
          return (
            <button
              key={p.id}
              type="button"
              onClick={() => onSelectProperty(p.id)}
              aria-pressed={active}
              className={cn(
                "min-h-[40px] px-3.5 rounded-full text-xs font-bold whitespace-nowrap border shrink-0 cursor-pointer transition-colors",
                active
                  ? "bg-[#14532D] border-[#14532D] text-white"
                  : "bg-white border-[#D6D3D1] text-[#1C1917]"
              )}
            >
              {p.active ? p.name : `${p.name} (Pasif)`}
            </button>
          );
        })}
      </div>

      {/* Full-Width 7-Column Monthly Grid (zero horizontal overflow at 375px) */}
      <section className="bg-white border border-[#E7E5E4] rounded-2xl overflow-hidden">
        <div className="flex items-center justify-between gap-2 px-3 py-2.5 border-b border-[#E7E5E4] bg-[#FAFAF9]">
          <button
            type="button"
            onClick={() => onShiftMonth(-1)}
            aria-label="Önceki ay"
            className="w-9 h-9 rounded-lg border border-[#D6D3D1] bg-white text-[#1C1917] flex items-center justify-center cursor-pointer"
          >
            <ChevronLeft size={16} />
          </button>
          <span className="text-sm font-bold text-[#1C1917] tabular-nums">
            {formatMonthTitleTr(year, month)}
          </span>
          <button
            type="button"
            onClick={() => onShiftMonth(1)}
            aria-label="Sonraki ay"
            className="w-9 h-9 rounded-lg border border-[#D6D3D1] bg-white text-[#1C1917] flex items-center justify-center cursor-pointer"
          >
            <ChevronRight size={16} />
          </button>
        </div>

        <div className="grid grid-cols-7 border-b border-[#E7E5E4] bg-[#F5F5F4]">
          {WEEKDAYS.map((wd) => (
            <div key={wd} className="py-1.5 text-center text-[10px] font-bold text-[#57534E] uppercase">
              {wd}
            </div>
          ))}
        </div>

        {activeProp && (
          <div className="grid grid-cols-7">
            {grid.map((day, idx) => {
              if (!day) {
                return (
                  <div
                    key={`pad-${idx}`}
                    className="h-[52px] border-b border-r border-[#F0EEEB] bg-[#FAFAF9]"
                  />
                );
              }

              const staying =
                gridReservations.find((r) => r.checkIn <= day && day < r.checkOut) ?? null;
              const blocking =
                !staying
                  ? (gridBlocks.find((b) => b.startDate <= day && day < b.endDate) ?? null)
                  : null;
              const departing = gridReservations.find((r) => r.checkOut === day) ?? null;
              const dayNum = Number(day.split("-")[2]);
              const isTd = day === today;
              const isCheckoutOnly = Boolean(departing && !staying && !blocking);
              const isBookable = activeProp.active && day >= today;

              return (
                <button
                  key={day}
                  type="button"
                  onClick={() => {
                    if (staying) {
                      onOpenReservation(staying, activeProp);
                    } else if (blocking) {
                      onTapBlock?.(blocking, activeProp);
                    } else if (isCheckoutOnly && departing && !isBookable) {
                      onOpenReservation(departing, activeProp);
                    } else if (isBookable) {
                      onOpenQuickHold(activeProp, day);
                    }
                  }}
                  disabled={!staying && !blocking && !isBookable && !isCheckoutOnly}
                  aria-label={`${activeProp.name} ${day}${activeProp.active ? "" : " pasif"}`}
                  className={cn(
                    "relative h-[52px] border-b border-r border-[#E7E5E4] p-1 flex flex-col items-center justify-between text-center overflow-hidden focus:outline-none focus:ring-2 focus:ring-inset focus:ring-[#14532D]",
                    staying
                      ? cn(DAY_BG[staying.status], "cursor-pointer")
                      : blocking
                        ? blocking.source === "ICAL"
                          ? "bg-[#F3E8FF] text-[#6B21A8] border-[#C084FC] cursor-pointer"
                          : "bg-[#E7E5E4] text-[#44403C] border-[#A8A29E] cursor-pointer"
                        : !activeProp.active
                          ? "bg-[#F5F5F4] text-[#78716C] cursor-default"
                          : day < today
                            ? "bg-[#FAFAF9] text-[#78716C] cursor-default"
                            : "bg-white text-[#1C1917] cursor-pointer",
                    isTd && "ring-2 ring-inset ring-[#14532D]"
                  )}
                >
                  {/* Crisp geometric diagonal split when guest checks out in the morning (afternoon free) */}
                  {isCheckoutOnly && departing && (
                    <span
                      aria-hidden="true"
                      className="absolute inset-0 pointer-events-none"
                      style={{
                        backgroundColor: DEPARTING_FILL[departing.status],
                        clipPath: "polygon(0 0, 100% 0, 0 100%)",
                      }}
                    />
                  )}

                  <span className="relative z-10 text-xs font-bold tabular-nums leading-none mt-0.5">
                    {dayNum}
                  </span>

                  <span className="relative z-10 text-[9px] font-bold leading-none truncate max-w-full">
                    {staying
                      ? staying.status === "HOLD"
                        ? "Ön Rez."
                        : staying.status === "PAID_IN_FULL"
                          ? "Tam"
                          : "Dolu"
                      : blocking
                        ? blocking.source === "ICAL"
                          ? "Dış"
                          : "Kapalı"
                        : isCheckoutOnly
                          ? "Çıkış"
                          : ""}
                  </span>
                </button>
              );
            })}
          </div>
        )}

        {/* Compact Status Legend */}
        <div className="flex items-center justify-between gap-2 px-3 py-2 border-t border-[#E7E5E4] bg-[#FAFAF9] text-[10px] text-[#57534E]">
          <span className="inline-flex items-center gap-1">
            <span className="w-2.5 h-2.5 rounded-sm bg-[#FEF3C7] border border-[#F59E0B]" />
            Ön Rez.
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="w-2.5 h-2.5 rounded-sm bg-[#DBEAFE] border border-[#93C5FD]" />
            Onaylı
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="w-2.5 h-2.5 rounded-sm bg-[#DCFCE7] border border-[#86EFAC]" />
            Tam
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="w-2.5 h-2.5 rounded-sm bg-white border border-[#D6D3D1]" />
            Müsait
          </span>
        </div>
      </section>

      {/* Vertical Feed of Reservations for Selected Villa & Month */}
      {activeProp && (
        <section className="space-y-2">
          <h3 className="text-xs font-bold text-[#57534E] uppercase tracking-wide px-1">
            Bu aydaki rezervasyonlar ({monthStays.length})
          </h3>

          {monthStays.length === 0 ? (
            <div className="bg-white border border-[#E7E5E4] rounded-2xl px-4 py-6 text-center text-xs text-[#57534E]">
              Bu ayda kayıtlı rezervasyon yok. Boş bir güne dokunup hemen rezervasyon açabilirsiniz.
            </div>
          ) : (
            <ul className="space-y-2">
              {monthStays.map((res) => {
                const style = RESERVATION_STATUS_STYLES[res.status];
                const nights = Math.max(1, diffDays(res.checkIn, res.checkOut));
                return (
                  <li key={res.id}>
                    <button
                      type="button"
                      onClick={() => onOpenReservation(res, activeProp)}
                      className="w-full bg-white border border-[#E7E5E4] rounded-2xl px-3.5 py-3 flex items-center justify-between gap-3 text-left cursor-pointer"
                    >
                      <div className="min-w-0 space-y-1">
                        <div className="flex items-center gap-2 flex-wrap">
                          <span className="text-sm font-bold text-[#1C1917] truncate">
                            {res.guestName}
                          </span>
                          <Badge className={style.className}>{style.shortLabel}</Badge>
                        </div>
                        <div className="text-xs text-[#57534E] tabular-nums">
                          {formatTrRange(res.checkIn, res.checkOut)} ({nights} gece)
                        </div>
                      </div>
                      <div className="text-right shrink-0 tabular-nums">
                        <div className="text-sm font-bold text-[#1C1917]">
                          {formatTry(res.totalAmountTry)}
                        </div>
                        {res.remainingAmountTry > 0 && (
                          <div className="text-[11px] font-semibold text-[#1E40AF]">
                            Kalan: {formatTry(res.remainingAmountTry)}
                          </div>
                        )}
                      </div>
                    </button>
                  </li>
                );
              })}
            </ul>
          )}
        </section>
      )}
    </div>
  );
}
