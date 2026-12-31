"use client";

import { AlertCircle, ChevronRight } from "lucide-react";
import type { TodayDashboardResponse } from "@/lib/types";

interface TodaySummaryStripProps {
  dashboard: TodayDashboardResponse | null;
  onOpenPendingHolds: () => void;
}

export function TodaySummaryStrip({ dashboard, onOpenPendingHolds }: TodaySummaryStripProps) {
  if (!dashboard) return null;

  const hasCheckIn = dashboard.todayCheckInCount > 0;
  const hasCheckOut = dashboard.todayCheckOutCount > 0;
  const hasHolds = dashboard.activeHoldCount > 0;
  const hasUnknown = dashboard.unknownBankPaymentsCount > 0;
  const allZero = !hasCheckIn && !hasCheckOut && !hasHolds && !hasUnknown;

  return (
    <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 rounded-xl bg-white border border-[#E7E5E4] text-xs">
      {allZero ? (
        <span className="text-[#57534E] font-medium">
          Bugün giriş-çıkış ve bekleyen kapora yok.
        </span>
      ) : (
        <div className="flex flex-wrap items-center gap-2 tabular-nums">
          {(hasCheckIn || hasCheckOut) && (
            <span className="font-semibold text-[#1C1917]">
              <span className="text-[#57534E] font-medium">Bugün: </span>
              {[
                hasCheckIn ? `${dashboard.todayCheckInCount} Giriş` : null,
                hasCheckOut ? `${dashboard.todayCheckOutCount} Çıkış` : null,
              ]
                .filter(Boolean)
                .join(" · ")}
            </span>
          )}

          {hasHolds && (
            <button
              type="button"
              onClick={onOpenPendingHolds}
              className="inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[11px] font-bold bg-[#FEF3C7] text-[#92400E] border border-[#F59E0B]/70 hover:bg-[#FDE68A]/70 cursor-pointer"
            >
              <span>{dashboard.activeHoldCount} Kapora Bekliyor</span>
              <ChevronRight size={13} />
            </button>
          )}
        </div>
      )}

      {hasUnknown && (
        <span className="inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-semibold bg-[#EDE9FE] text-[#6D28D9] border border-[#C4B5FD] tabular-nums">
          <AlertCircle size={12} />
          {dashboard.unknownBankPaymentsCount} Banka Onayı Bekliyor
        </span>
      )}
    </div>
  );
}
