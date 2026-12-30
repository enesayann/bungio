"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { CalendarDays, ListChecks, Plus } from "lucide-react";
import { cn } from "@/lib/utils";

interface MobileBottomNavProps {
  onNewReservation: () => void;
}

export function MobileBottomNav({ onNewReservation }: MobileBottomNavProps) {
  const pathname = usePathname();
  const isCalendar = pathname === "/" || pathname.startsWith("/calendar");
  const isReservations = pathname.startsWith("/reservations");

  return (
    <nav
      aria-label="Mobil alt menü"
      className="lg:hidden fixed bottom-0 inset-x-0 z-30 bg-white border-t border-[#E7E5E4] pb-[env(safe-area-inset-bottom)]"
    >
      <div className="grid grid-cols-3 h-[64px] px-3 items-center gap-2">
        <Link
          href="/calendar"
          aria-current={isCalendar ? "page" : undefined}
          className={cn(
            "min-h-[48px] rounded-xl flex flex-col items-center justify-center gap-0.5 text-[11px] font-semibold transition-colors",
            isCalendar ? "text-[#14532D] bg-[#DCFCE7]/50" : "text-[#57534E] hover:bg-[#F5F5F4]"
          )}
        >
          <CalendarDays size={20} />
          <span>Takvim</span>
        </Link>

        <button
          type="button"
          onClick={onNewReservation}
          className="min-h-[48px] rounded-xl bg-[#14532D] hover:bg-[#166534] text-white flex items-center justify-center gap-1.5 text-sm font-bold cursor-pointer"
        >
          <Plus size={19} strokeWidth={2.5} />
          <span>Yeni</span>
        </button>

        <Link
          href="/reservations"
          aria-current={isReservations ? "page" : undefined}
          className={cn(
            "min-h-[48px] rounded-xl flex flex-col items-center justify-center gap-0.5 text-[11px] font-semibold transition-colors",
            isReservations ? "text-[#14532D] bg-[#DCFCE7]/50" : "text-[#57534E] hover:bg-[#F5F5F4]"
          )}
        >
          <ListChecks size={20} />
          <span>Rezervasyonlar</span>
        </Link>
      </div>
    </nav>
  );
}
