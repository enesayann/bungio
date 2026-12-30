"use client";

import { Building2, CalendarDays, LogOut, Rows3, Search } from "lucide-react";
import type { Business } from "@/lib/types";

interface TopBarProps {
  businesses: Business[];
  selectedBusinessId: string;
  onSelectBusiness: (id: string) => void;
  viewMode: "timeline" | "monthly";
  onChangeView: (mode: "timeline" | "monthly") => void;
  onOpenFinder: () => void;
  onOpenManage: () => void;
  onLogout: () => void;
}

export function TopBar({
  businesses,
  selectedBusinessId,
  onSelectBusiness,
  viewMode,
  onChangeView,
  onOpenFinder,
  onOpenManage,
  onLogout,
}: TopBarProps) {
  return (
    <header className="bg-white border-b border-[#e7e5e4] sticky top-0 z-30">
      <div className="max-w-7xl mx-auto px-3 py-2 space-y-2">
        {/* Row 1: Brand + Business Selector + Logout */}
        <div className="flex items-center gap-2">
          <span className="text-base font-bold text-[#14532d] shrink-0 tracking-tight">Villagov</span>

          <select
            aria-label="İşletme seç"
            value={selectedBusinessId}
            onChange={(e) => onSelectBusiness(e.target.value)}
            className="flex-1 min-w-0 min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-sm font-medium text-[#1c1917] focus:outline-none focus:ring-2 focus:ring-[#14532d]"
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
            onClick={onLogout}
            aria-label="Çıkış yap"
            className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-md border border-[#d6d3d1] text-[#57534e] hover:bg-[#f5f5f4] shrink-0"
          >
            <LogOut size={18} />
          </button>
        </div>

        {/* Row 2: View toggle + Quick vacancy finder + Business/Villa management */}
        <div className="flex items-center justify-between gap-1.5">
          <div className="inline-flex rounded-md border border-[#d6d3d1] overflow-hidden shrink-0">
            <button
              type="button"
              onClick={() => onChangeView("timeline")}
              className={`min-h-[44px] px-2 flex items-center gap-1 text-[11px] font-semibold ${
                viewMode === "timeline"
                  ? "bg-[#14532d] text-white"
                  : "bg-white text-[#1c1917] hover:bg-[#f5f5f4]"
              }`}
            >
              <Rows3 size={14} />
              <span>Çizelge</span>
            </button>
            <button
              type="button"
              onClick={() => onChangeView("monthly")}
              className={`min-h-[44px] px-2 flex items-center gap-1 text-[11px] font-semibold border-l border-[#d6d3d1] ${
                viewMode === "monthly"
                  ? "bg-[#14532d] text-white"
                  : "bg-white text-[#1c1917] hover:bg-[#f5f5f4]"
              }`}
            >
              <CalendarDays size={14} />
              <span>Aylık</span>
            </button>
          </div>

          <button
            type="button"
            onClick={onOpenFinder}
            className="min-h-[44px] px-2 flex items-center gap-1 rounded-md border border-[#14532d] bg-white text-[#14532d] hover:bg-[#f0fdf4] text-[11px] font-semibold whitespace-nowrap shrink-0"
          >
            <Search size={14} />
            <span>Boş villa bul</span>
          </button>

          <button
            type="button"
            onClick={onOpenManage}
            className="min-h-[44px] px-2 flex items-center gap-1 rounded-md border border-[#d6d3d1] bg-white text-[#1c1917] hover:bg-[#f5f5f4] text-[11px] font-semibold whitespace-nowrap shrink-0"
          >
            <Building2 size={14} />
            <span>İşletme</span>
          </button>
        </div>
      </div>
    </header>
  );
}
