"use client";

import { Building2, CalendarDays, Plus, Search } from "lucide-react";

interface MobileBottomNavProps {
  calendarActive: boolean;
  finderOpen: boolean;
  manageOpen: boolean;
  onTapCalendar: () => void;
  onTapFinder: () => void;
  onTapManage: () => void;
  onTapAdd: () => void;
}

export function MobileBottomNav({
  calendarActive,
  finderOpen,
  manageOpen,
  onTapCalendar,
  onTapFinder,
  onTapManage,
  onTapAdd,
}: MobileBottomNavProps) {
  return (
    <nav
      aria-label="Mobil alt menü"
      className="fixed bottom-0 inset-x-0 z-30 bg-white border-t border-[#e7e5e4] pb-[env(safe-area-inset-bottom)]"
    >
      <div className="grid grid-cols-4 h-[58px] px-1.5 gap-1 items-center">
        <button
          type="button"
          onClick={onTapCalendar}
          aria-current={calendarActive ? "page" : undefined}
          className={`min-h-[48px] rounded-md flex flex-col items-center justify-center gap-0.5 text-[10px] font-semibold ${
            calendarActive ? "text-[#14532d] bg-[#f0fdf4]" : "text-[#57534e]"
          }`}
        >
          <CalendarDays size={18} />
          <span>Takvim</span>
        </button>

        <button
          type="button"
          onClick={onTapFinder}
          className={`min-h-[48px] rounded-md flex flex-col items-center justify-center gap-0.5 text-[10px] font-semibold ${
            finderOpen ? "text-[#14532d] bg-[#f0fdf4]" : "text-[#57534e]"
          }`}
        >
          <Search size={18} />
          <span>Boş Bul</span>
        </button>

        <button
          type="button"
          onClick={onTapManage}
          className={`min-h-[48px] rounded-md flex flex-col items-center justify-center gap-0.5 text-[10px] font-semibold ${
            manageOpen ? "text-[#14532d] bg-[#f0fdf4]" : "text-[#57534e]"
          }`}
        >
          <Building2 size={18} />
          <span>Tesisler</span>
        </button>

        <button
          type="button"
          onClick={onTapAdd}
          className="min-h-[44px] mx-0.5 rounded-md bg-[#14532d] text-white flex flex-col items-center justify-center gap-0.5 text-[10px] font-bold"
        >
          <Plus size={18} />
          <span>Ekle</span>
        </button>
      </div>
    </nav>
  );
}
