"use client";

import { CalendarDays, ChevronLeft, ChevronRight, Rows3, SlidersHorizontal } from "lucide-react";
import { getMonthOptions, monthStartYmd, parseYmd, todayIstanbul } from "@/lib/dates";
import type { Business } from "@/lib/types";

interface MobileTopBarProps {
  businesses: Business[];
  selectedBusinessId: string;
  viewMode: "timeline" | "monthly";
  fromDate: string;
  dayCount: 14 | 30;
  activeFilterCount: number;
  onSelectBusiness: (id: string) => void;
  onChangeView: (mode: "timeline" | "monthly") => void;
  onOpenFilters: () => void;
  onShiftWindow: (deltaDays: number) => void;
  onJumpDate: (ymd: string) => void;
}

export function MobileTopBar({
  businesses,
  selectedBusinessId,
  viewMode,
  fromDate,
  dayCount,
  activeFilterCount,
  onSelectBusiness,
  onChangeView,
  onOpenFilters,
  onShiftWindow,
  onJumpDate,
}: MobileTopBarProps) {
  const today = todayIstanbul();
  const parsedFrom = parseYmd(fromDate);
  const monthOptions = getMonthOptions(parsedFrom.year, parsedFrom.month);
  const currentMonthValue = `${parsedFrom.year}-${String(parsedFrom.month).padStart(2, "0")}`;

  return (
    <header className="bg-white border-b border-[#e7e5e4] sticky top-0 z-30">
      {/* Row 1: Business selector + Filter icon (with badge) + Timeline/Monthly icon toggle */}
      <div className="px-2.5 py-1.5 flex items-center gap-1.5">
        <select
          aria-label="İşletme seç"
          value={selectedBusinessId}
          onChange={(e) => onSelectBusiness(e.target.value)}
          style={{ fontSize: "13px" }}
          className="flex-1 min-w-0 h-[38px] rounded-md border border-[#d6d3d1] bg-white px-2 font-semibold text-[#1c1917] focus:outline-none focus:ring-2 focus:ring-[#14532d]"
        >
          <option value="">Tüm İşletmeler</option>
          {businesses.map((b) => (
            <option key={b.id} value={b.id}>
              {b.name}
            </option>
          ))}
        </select>

        <button
          type="button"
          onClick={onOpenFilters}
          aria-label="Filtreler"
          className={`relative h-[38px] px-2.5 inline-flex items-center gap-1 rounded-md border text-xs font-semibold shrink-0 ${
            activeFilterCount > 0
              ? "border-[#14532d] bg-[#f0fdf4] text-[#14532d]"
              : "border-[#d6d3d1] bg-white text-[#1c1917] hover:bg-[#f5f5f4]"
          }`}
        >
          <SlidersHorizontal size={15} />
          <span>Filtre</span>
          {activeFilterCount > 0 && (
            <span className="min-w-[16px] h-[16px] px-1 rounded-full bg-[#14532d] text-white text-[10px] font-bold leading-[16px] text-center font-mono tabular-nums">
              {activeFilterCount}
            </span>
          )}
        </button>

        <div className="inline-flex rounded-md border border-[#d6d3d1] overflow-hidden shrink-0">
          <button
            type="button"
            onClick={() => onChangeView("timeline")}
            aria-label="Çizelge görünümü"
            aria-pressed={viewMode === "timeline"}
            className={`w-[36px] h-[38px] flex items-center justify-center ${
              viewMode === "timeline"
                ? "bg-[#14532d] text-white"
                : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
            }`}
          >
            <Rows3 size={16} />
          </button>
          <button
            type="button"
            onClick={() => onChangeView("monthly")}
            aria-label="Aylık görünüm"
            aria-pressed={viewMode === "monthly"}
            className={`w-[36px] h-[38px] flex items-center justify-center border-l border-[#d6d3d1] ${
              viewMode === "monthly"
                ? "bg-[#14532d] text-white"
                : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
            }`}
          >
            <CalendarDays size={16} />
          </button>
        </div>
      </div>

      {/* Row 2: Date navigation (timeline mode only) */}
      {viewMode === "timeline" && (
        <div className="px-2.5 py-1.5 border-t border-[#f0eeeb] flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => onShiftWindow(dayCount === 30 ? -14 : -7)}
            aria-label="Önceki dönem"
            className="w-[34px] h-[34px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white text-[#1c1917] shrink-0"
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
            style={{ fontSize: "13px" }}
            className="flex-1 min-w-0 h-[34px] rounded-md border border-[#d6d3d1] bg-white px-2 font-bold text-[#1c1917] text-center focus:outline-none focus:ring-2 focus:ring-[#14532d]"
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
            className="w-[34px] h-[34px] flex items-center justify-center rounded-md border border-[#d6d3d1] bg-white text-[#1c1917] shrink-0"
          >
            <ChevronRight size={16} />
          </button>

          <button
            type="button"
            onClick={() => onJumpDate(today)}
            className="h-[34px] px-2.5 rounded-md border border-[#d6d3d1] bg-white text-xs font-semibold text-[#1c1917] shrink-0"
          >
            Bugün
          </button>
        </div>
      )}
    </header>
  );
}
