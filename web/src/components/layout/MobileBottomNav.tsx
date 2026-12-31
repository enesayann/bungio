"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { CalendarDays, ListChecks, Plus, Wallet } from "lucide-react";
import { cn } from "@/lib/utils";

interface MobileBottomNavProps {
  onNewReservation: () => void;
}

export function MobileBottomNav({ onNewReservation }: MobileBottomNavProps) {
  const pathname = usePathname();
  const isCalendar = pathname === "/" || pathname.startsWith("/calendar");
  const isReservations = pathname.startsWith("/reservations");
  const isFinance = pathname.startsWith("/finance");

  return (
    <nav
      aria-label="Mobil alt menü"
      className="lg:hidden fixed bottom-0 inset-x-0 z-30 bg-white border-t border-[#E7E5E4] pb-[env(safe-area-inset-bottom)]"
    >
      <div className="grid grid-cols-4 h-[64px] px-2 items-center gap-1.5">
        <Link
          href="/calendar"
          aria-current={isCalendar ? "page" : undefined}
          className={cn(
            "min-h-[48px] rounded-xl flex flex-col items-center justify-center gap-0.5 text-[10px] font-semibold transition-colors",
            isCalendar ? "text-[#14532D] bg-[#DCFCE7]/50" : "text-[#57534E] hover:bg-[#F5F5F4]"
          )}
        >
          <CalendarDays size={19} />
          <span>Takvim</span>
        </Link>

        <button
          type="button"
          onClick={onNewReservation}
          className="min-h-[48px] rounded-xl bg-[#14532D] hover:bg-[#166534] text-white flex flex-col items-center justify-center gap-0.5 text-[10px] font-bold cursor-pointer"
        >
          <Plus size={19} strokeWidth={2.5} />
          <span>Yeni</span>
        </button>

        <Link
          href="/reservations"
          aria-current={isReservations ? "page" : undefined}
          className={cn(
            "min-h-[48px] rounded-xl flex flex-col items-center justify-center gap-0.5 text-[10px] font-semibold transition-colors",
            isReservations ? "text-[#14532D] bg-[#DCFCE7]/50" : "text-[#57534E] hover:bg-[#F5F5F4]"
          )}
        >
          <ListChecks size={19} />
          <span>Kayıtlar</span>
        </Link>

        <Link
          href="/finance"
          aria-current={isFinance ? "page" : undefined}
          className={cn(
            "min-h-[48px] rounded-xl flex flex-col items-center justify-center gap-0.5 text-[10px] font-semibold transition-colors",
            isFinance ? "text-[#14532D] bg-[#DCFCE7]/50" : "text-[#57534E] hover:bg-[#F5F5F4]"
          )}
        >
          <Wallet size={19} />
          <span>Kasa</span>
        </Link>
      </div>
    </nav>
  );
}
