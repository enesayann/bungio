"use client";

import { AlertCircle } from "lucide-react";
import type { TodayDashboardResponse } from "@/lib/types";

interface TodaySummaryStripProps {
  dashboard: TodayDashboardResponse | null;
}

export function TodaySummaryStrip({ dashboard }: TodaySummaryStripProps) {
  if (!dashboard) return null;

  return (
    <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 rounded-xl bg-white border border-[#E7E5E4] text-xs">
      <p className="font-semibold text-[#1C1917] tabular-nums">
        <span className="text-[#57534E] font-medium">Bugün: </span>
        <span>{dashboard.todayCheckInCount} Giriş</span>
        <span className="mx-1.5 text-[#D6D3D1]">·</span>
        <span>{dashboard.todayCheckOutCount} Çıkış</span>
        <span className="mx-1.5 text-[#D6D3D1]">·</span>
        <span className="text-[#92400E]">{dashboard.activeHoldCount} Bekleyen HOLD</span>
      </p>

      {dashboard.unknownBankPaymentsCount > 0 && (
        <span className="inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-semibold bg-[#EDE9FE] text-[#6D28D9] border border-[#C4B5FD] tabular-nums">
          <AlertCircle size={12} />
          {dashboard.unknownBankPaymentsCount} Banka Sorgusu
        </span>
      )}
    </div>
  );
}
