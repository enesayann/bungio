"use client";

import type { Business } from "@/lib/types";

interface DesktopTopStripProps {
  businesses: Business[];
  selectedBusinessId: string;
  viewMode: "timeline" | "monthly";
  onSelectBusiness: (id: string) => void;
  onChangeView: (mode: "timeline" | "monthly") => void;
}

export function DesktopTopStrip({
  businesses,
  selectedBusinessId,
  viewMode,
  onSelectBusiness,
  onChangeView,
}: DesktopTopStripProps) {
  return (
    <div className="flex items-center justify-between gap-3 px-4 py-2.5 bg-white border-b border-[#e7e5e4] sticky top-0 z-30">
      <div className="flex items-center gap-2.5">
        <h1 className="text-base font-bold text-[#1c1917]">Takvim</h1>
        <select
          aria-label="İşletme seç"
          value={selectedBusinessId}
          onChange={(e) => onSelectBusiness(e.target.value)}
          className="min-h-[38px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-xs font-semibold text-[#1c1917]"
        >
          <option value="">Tüm İşletmeler</option>
          {businesses.map((b) => (
            <option key={b.id} value={b.id}>
              {b.name}
            </option>
          ))}
        </select>
      </div>

      <div className="flex items-center gap-2">
        <div className="inline-flex rounded-md border border-[#d6d3d1] overflow-hidden">
          <button
            type="button"
            onClick={() => onChangeView("timeline")}
            className={`min-h-[38px] px-3 text-xs font-semibold ${
              viewMode === "timeline"
                ? "bg-[#14532d] text-white"
                : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
            }`}
          >
            Çizelge
          </button>
          <button
            type="button"
            onClick={() => onChangeView("monthly")}
            className={`min-h-[38px] px-3 text-xs font-semibold border-l border-[#d6d3d1] ${
              viewMode === "monthly"
                ? "bg-[#14532d] text-white"
                : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
            }`}
          >
            Aylık
          </button>
        </div>
      </div>
    </div>
  );
}
