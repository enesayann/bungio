"use client";

import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { Building2, CalendarDays, ListChecks, LogOut, Plus, Wallet } from "lucide-react";
import { apiRequest } from "@/lib/api";
import { cn } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { BrandLogo } from "@/components/layout/BrandLogo";

interface DesktopTopNavProps {
  onNewReservation: () => void;
  onOpenManage?: () => void;
}

export function DesktopTopNav({ onNewReservation, onOpenManage }: DesktopTopNavProps) {
  const pathname = usePathname();
  const router = useRouter();
  const isCalendar = pathname === "/" || pathname.startsWith("/calendar");
  const isReservations = pathname.startsWith("/reservations");
  const isFinance = pathname.startsWith("/finance");

  async function handleLogout() {
    await apiRequest("/api/auth/logout", { method: "POST" }).catch(() => {});
    router.replace("/login");
    router.refresh();
  }

  return (
    <header className="hidden lg:flex items-center justify-between gap-4 px-6 h-[60px] bg-white border-b border-[#E7E5E4] sticky top-0 z-30">
      <div className="flex items-center gap-6">
        <Link href="/calendar" aria-label="Bungio" className="inline-flex items-center">
          <BrandLogo variant="light" size="sm" />
        </Link>

        <nav aria-label="Ana menü" className="flex items-center gap-1">
          <Link
            href="/calendar"
            className={cn(
              "min-h-[38px] px-3 rounded-lg inline-flex items-center gap-2 text-sm font-semibold transition-colors",
              isCalendar
                ? "bg-[#DCFCE7] text-[#14532D]"
                : "text-[#57534E] hover:bg-[#F5F5F4] hover:text-[#1C1917]"
            )}
          >
            <CalendarDays size={16} />
            <span>Takvim</span>
          </Link>

          <Link
            href="/reservations"
            className={cn(
              "min-h-[38px] px-3 rounded-lg inline-flex items-center gap-2 text-sm font-semibold transition-colors",
              isReservations
                ? "bg-[#DCFCE7] text-[#14532D]"
                : "text-[#57534E] hover:bg-[#F5F5F4] hover:text-[#1C1917]"
            )}
          >
            <ListChecks size={16} />
            <span>Rezervasyonlar</span>
          </Link>

          <Link
            href="/finance"
            className={cn(
              "min-h-[38px] px-3 rounded-lg inline-flex items-center gap-2 text-sm font-semibold transition-colors",
              isFinance
                ? "bg-[#DCFCE7] text-[#14532D]"
                : "text-[#57534E] hover:bg-[#F5F5F4] hover:text-[#1C1917]"
            )}
          >
            <Wallet size={16} />
            <span>Kasa</span>
          </Link>

          {onOpenManage && (
            <button
              type="button"
              onClick={onOpenManage}
              className="min-h-[38px] px-3 rounded-lg inline-flex items-center gap-2 text-sm font-semibold text-[#57534E] hover:bg-[#F5F5F4] hover:text-[#1C1917] cursor-pointer"
            >
              <Building2 size={16} />
              <span>Tesisler</span>
            </button>
          )}
        </nav>
      </div>

      <div className="flex items-center gap-2.5">
        <Button size="sm" onClick={onNewReservation} className="min-h-[40px] px-4 text-sm">
          <Plus size={16} />
          <span>Yeni Rezervasyon</span>
        </Button>

        <Button
          variant="outline"
          size="sm"
          onClick={handleLogout}
          className="min-h-[40px] px-3 text-[#57534E]"
          aria-label="Çıkış Yap"
        >
          <LogOut size={16} />
          <span>Çıkış</span>
        </Button>
      </div>
    </header>
  );
}
