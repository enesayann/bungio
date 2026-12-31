"use client";

import { CalendarDays, LayoutList } from "lucide-react";
import { MobileDailyView } from "@/components/calendar/MobileDailyView";
import { MobileMonthlyView } from "@/components/calendar/MobileMonthlyView";
import type { HousekeepingStatus, Property, PropertyBlock, Reservation } from "@/lib/types";

interface MobileCalendarShellProps {
  mode: "daily" | "monthly";
  onChangeMode: (mode: "daily" | "monthly") => void;
  fromDate: string;
  selectedDate: string;
  monthYear: number;
  monthNum: number;
  selectedPropertyId: string;
  properties: Property[];
  reservations: Reservation[];
  blocks?: PropertyBlock[];
  onSelectDate: (ymd: string) => void;
  onShiftWeek: (deltaDays: number) => void;
  onJumpToday: () => void;
  onSelectProperty: (id: string) => void;
  onShiftMonth: (delta: number) => void;
  onOpenQuickHold: (property: Property, day: string, suggestedCheckOut?: string) => void;
  onOpenReservation: (reservation: Reservation, property: Property) => void;
  onTapBlock?: (block: PropertyBlock, property: Property) => void;
  onHousekeepingChange?: (property: Property, next: HousekeepingStatus) => void;
}

export function MobileCalendarShell({
  mode,
  onChangeMode,
  fromDate,
  selectedDate,
  monthYear,
  monthNum,
  selectedPropertyId,
  properties,
  reservations,
  blocks = [],
  onSelectDate,
  onShiftWeek,
  onJumpToday,
  onSelectProperty,
  onShiftMonth,
  onOpenQuickHold,
  onOpenReservation,
  onTapBlock,
  onHousekeepingChange,
}: MobileCalendarShellProps) {
  return (
    <div className="space-y-3">
      {/* Vertical-first Segmented Mode Switcher */}
      <div
        role="tablist"
        aria-label="Mobil takvim görünümü"
        className="grid grid-cols-2 gap-1 p-1 rounded-xl bg-[#F5F5F4] border border-[#E7E5E4]"
      >
        <button
          type="button"
          role="tab"
          aria-selected={mode === "daily"}
          onClick={() => onChangeMode("daily")}
          className={`min-h-[40px] rounded-lg text-xs font-bold inline-flex items-center justify-center gap-1.5 transition-colors cursor-pointer ${
            mode === "daily"
              ? "bg-white text-[#14532D] border border-[#E7E5E4]"
              : "text-[#57534E]"
          }`}
        >
          <LayoutList size={15} />
          <span>Günlük</span>
        </button>

        <button
          type="button"
          role="tab"
          aria-selected={mode === "monthly"}
          onClick={() => onChangeMode("monthly")}
          className={`min-h-[40px] rounded-lg text-xs font-bold inline-flex items-center justify-center gap-1.5 transition-colors cursor-pointer ${
            mode === "monthly"
              ? "bg-white text-[#14532D] border border-[#E7E5E4]"
              : "text-[#57534E]"
          }`}
        >
          <CalendarDays size={15} />
          <span>Aylık</span>
        </button>
      </div>

      {mode === "daily" ? (
        <MobileDailyView
          fromDate={fromDate}
          selectedDate={selectedDate}
          properties={properties}
          reservations={reservations}
          blocks={blocks}
          onSelectDate={onSelectDate}
          onShiftWeek={onShiftWeek}
          onJumpToday={onJumpToday}
          onOpenQuickHold={onOpenQuickHold}
          onOpenReservation={onOpenReservation}
          onTapBlock={onTapBlock}
          onHousekeepingChange={onHousekeepingChange}
        />
      ) : (
        <MobileMonthlyView
          year={monthYear}
          month={monthNum}
          properties={properties}
          selectedPropertyId={selectedPropertyId}
          reservations={reservations}
          blocks={blocks}
          onSelectProperty={onSelectProperty}
          onShiftMonth={onShiftMonth}
          onOpenQuickHold={onOpenQuickHold}
          onOpenReservation={onOpenReservation}
          onTapBlock={onTapBlock}
        />
      )}
    </div>
  );
}
