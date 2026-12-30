"use client";

import {
  Building2,
  CalendarDays,
  CreditCard,
  LayoutDashboard,
  ListChecks,
  LogOut,
  Settings,
} from "lucide-react";

interface DesktopSidebarProps {
  onOpenManage: () => void;
  onOpenFinder: () => void;
  onLogout: () => void;
}

export function DesktopSidebar({ onOpenManage, onOpenFinder, onLogout }: DesktopSidebarProps) {
  return (
    <aside className="flex flex-col w-[204px] shrink-0 bg-white border-r border-[#e7e5e4] sticky top-0 h-dvh px-3 py-4">
      <div className="px-2.5 pb-4 mb-2 border-b border-[#e7e5e4]">
        <div className="text-xl font-extrabold text-[#14532d] tracking-tight">Villagov</div>
        <div className="text-[11px] text-[#57534e] mt-0.5">İşletmeci Paneli</div>
      </div>

      <nav className="flex flex-col gap-1" aria-label="Ana menü">
        <button
          type="button"
          className="min-h-[44px] px-2.5 rounded-md flex items-center gap-2.5 text-sm font-semibold bg-[#f0fdf4] text-[#14532d] border border-[#bbf7d0] text-left"
        >
          <CalendarDays size={17} />
          <span>Takvim</span>
        </button>

        <button
          type="button"
          onClick={onOpenFinder}
          className="min-h-[44px] px-2.5 rounded-md flex items-center gap-2.5 text-sm font-medium text-[#44403c] hover:bg-[#f5f5f4] text-left"
        >
          <ListChecks size={17} />
          <span>Boş Villa Bul</span>
        </button>

        <button
          type="button"
          onClick={onOpenManage}
          className="min-h-[44px] px-2.5 rounded-md flex items-center gap-2.5 text-sm font-medium text-[#44403c] hover:bg-[#f5f5f4] text-left"
        >
          <Building2 size={17} />
          <span>Tesisler &amp; İşletme</span>
        </button>

        <div className="pt-3 mt-2 border-t border-[#f0eeeb] space-y-1">
          <div className="px-2.5 py-1 text-[10px] font-bold uppercase tracking-wider text-[#a8a29e]">
            Sonraki Fazlar
          </div>
          <div className="min-h-[38px] px-2.5 flex items-center gap-2.5 text-xs font-medium text-[#a8a29e]">
            <LayoutDashboard size={15} />
            <span>Genel Bakış</span>
          </div>
          <div className="min-h-[38px] px-2.5 flex items-center gap-2.5 text-xs font-medium text-[#a8a29e]">
            <CreditCard size={15} />
            <span>Ödemeler &amp; Mizan</span>
          </div>
          <div className="min-h-[38px] px-2.5 flex items-center gap-2.5 text-xs font-medium text-[#a8a29e]">
            <Settings size={15} />
            <span>Ayarlar</span>
          </div>
        </div>
      </nav>

      <div className="mt-auto space-y-3">
        <div className="rounded-md bg-[#f5f5f4] border border-[#e7e5e4] p-2.5 text-[11px] leading-snug text-[#57534e]">
          Canlı OTA (Airbnb / Booking) senkronizasyonu sonraki fazdadır; kanal bilgisi kayıt amaçlıdır.
        </div>

        <button
          type="button"
          onClick={onLogout}
          className="w-full min-h-[44px] px-2.5 rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4] flex items-center gap-2 text-sm font-medium text-[#44403c]"
        >
          <LogOut size={16} />
          <span>Çıkış Yap</span>
        </button>
      </div>
    </aside>
  );
}
