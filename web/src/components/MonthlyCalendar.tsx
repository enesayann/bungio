"use client";

import { ChevronLeft, ChevronRight } from "lucide-react";
import { formatMonthTitleTr, getMonthGrid, todayIstanbul } from "@/lib/dates";
import type { Property, Reservation } from "@/lib/types";
import { DayCellLayers, getDayOccupancy } from "@/components/CalendarCellContent";

const WEEK_HEADERS = ["Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz"];

interface MonthlyCalendarProps {
  year: number;
  month: number;
  properties: Property[];
  selectedPropertyId: string;
  reservations: Reservation[];
  onSelectProperty: (id: string) => void;
  onShiftMonth: (delta: number) => void;
  onTapEmptyDay: (property: Property, day: string) => void;
  onTapReservation: (reservation: Reservation, property: Property) => void;
}

export function MonthlyCalendar({
  year,
  month,
  properties,
  selectedPropertyId,
  reservations,
  onSelectProperty,
  onShiftMonth,
  onTapEmptyDay,
  onTapReservation,
}: MonthlyCalendarProps) {
  const activeProp = properties.find((p) => p.id === selectedPropertyId) ?? properties[0] ?? null;
  const grid = getMonthGrid(year, month);
  const today = todayIstanbul();
  const propRes = activeProp ? reservations.filter((r) => r.propertyId === activeProp.id) : [];

  return (
    <section className="bg-white border border-[#e7e5e4] rounded-lg overflow-hidden">
      <div className="px-3 py-2 border-b border-[#e7e5e4] space-y-2 bg-[#fafaf9]">
        <select
          aria-label="Villa seç"
          value={activeProp?.id ?? ""}
          onChange={(e) => onSelectProperty(e.target.value)}
          className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-sm font-semibold text-[#1c1917] focus:outline-none focus:ring-2 focus:ring-[#14532d]"
        >
          {properties.length === 0 && <option value="">Aktif villa yok</option>}
          {properties.map((p) => (
            <option key={p.id} value={p.id}>
              {p.name} — {p.businessName}
            </option>
          ))}
        </select>

        <div className="flex items-center justify-between gap-2">
          <button
            type="button"
            onClick={() => onShiftMonth(-1)}
            aria-label="Önceki ay"
            className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4]"
          >
            <ChevronLeft size={18} />
          </button>
          <span className="text-sm font-bold text-[#1c1917]">{formatMonthTitleTr(year, month)}</span>
          <button
            type="button"
            onClick={() => onShiftMonth(1)}
            aria-label="Sonraki ay"
            className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4]"
          >
            <ChevronRight size={18} />
          </button>
        </div>
      </div>

      <div className="grid grid-cols-7 border-b border-[#e7e5e4] bg-[#f5f5f4]">
        {WEEK_HEADERS.map((h) => (
          <div key={h} className="py-1.5 text-center text-[11px] font-semibold text-[#57534e]">
            {h}
          </div>
        ))}
      </div>

      {activeProp ? (
        <div className="grid grid-cols-7">
          {grid.map((day, idx) => {
            if (!day) {
              return (
                <div
                  key={`pad-${idx}`}
                  className="h-[60px] border-b border-r border-[#e7e5e4] bg-[#fafaf9]"
                />
              );
            }
            const occ = getDayOccupancy(propRes, day);
            const dayNum = Number(day.split("-")[2]);
            const isToday = day === today;
            return (
              <button
                key={day}
                type="button"
                onClick={() => {
                  if (occ.staying) {
                    onTapReservation(occ.staying, activeProp);
                  } else {
                    onTapEmptyDay(activeProp, day);
                  }
                }}
                aria-label={`${activeProp.name} ${day}`}
                className={`h-[60px] p-0 border-b border-r border-[#e7e5e4] text-left focus:outline-none focus:ring-2 focus:ring-inset focus:ring-[#14532d] ${
                  isToday ? "ring-1 ring-inset ring-[#14532d]" : ""
                }`}
              >
                <DayCellLayers
                  occupancy={occ}
                  compact
                  labelPrefix={
                    <span
                      className={`text-[11px] font-bold font-mono tabular-nums px-0.5 rounded-sm ${
                        occ.departing && !occ.staying ? "bg-white/90 text-[#1c1917]" : ""
                      }`}
                    >
                      {dayNum}
                    </span>
                  }
                />
              </button>
            );
          })}
        </div>
      ) : (
        <div className="px-4 py-10 text-center text-sm text-[#57534e]">
          Takvimi görmek için önce bir villa ekleyin.
        </div>
      )}
    </section>
  );
}
