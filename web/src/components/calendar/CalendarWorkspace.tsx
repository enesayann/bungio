"use client";

import { useCallback, useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { Building2, LogOut, Plus } from "lucide-react";
import { ApiClientError, apiRequest } from "@/lib/api";
import { addDays, todayIstanbul } from "@/lib/dates";
import { useIsDesktop } from "@/hooks/useIsDesktop";
import { DesktopTopNav } from "@/components/layout/DesktopTopNav";
import { MobileBottomNav } from "@/components/layout/MobileBottomNav";
import { TodaySummaryStrip } from "@/components/calendar/TodaySummaryStrip";
import { TapeChartGrid } from "@/components/calendar/TapeChartGrid";
import { QuickHoldDrawer } from "@/components/calendar/QuickHoldDrawer";
import { DepositPaymentDrawer } from "@/components/calendar/DepositPaymentDrawer";
import { ManageEntitiesSheet } from "@/components/ManageEntitiesSheet";
import { Button } from "@/components/ui/button";
import type {
  Business,
  CalendarResponse,
  Property,
  Reservation,
  TodayDashboardResponse,
} from "@/lib/types";

export function CalendarWorkspace() {
  const router = useRouter();
  const isDesktop = useIsDesktop();
  const dayCount: 7 | 14 = isDesktop ? 14 : 7;

  const [fromDate, setFromDate] = useState(() => todayIstanbul());
  const [businesses, setBusinesses] = useState<Business[]>([]);
  const [calendar, setCalendar] = useState<CalendarResponse | null>(null);
  const [dashboard, setDashboard] = useState<TodayDashboardResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [manageOpen, setManageOpen] = useState(false);
  const [quickHoldCtx, setQuickHoldCtx] = useState<{
    property: Property | null;
    checkIn: string;
    checkOut?: string;
    key: number;
  } | null>(null);
  const [detailCtx, setDetailCtx] = useState<{
    reservation: Reservation;
    property: Property | null;
    key: number;
  } | null>(null);

  const fetchAll = useCallback(async (targetFrom: string, targetDays: number) => {
    const to = addDays(targetFrom, targetDays);
    const qs = new URLSearchParams({ from: targetFrom, to });
    const [calData, dashData, bizData] = await Promise.all([
      apiRequest<CalendarResponse>(`/api/proxy/calendar?${qs}`),
      apiRequest<TodayDashboardResponse>("/api/proxy/dashboard/today"),
      apiRequest<Business[]>("/api/proxy/businesses"),
    ]);
    setCalendar(calData);
    setDashboard(dashData);
    setBusinesses(bizData);
    setError(null);
  }, []);

  useEffect(() => {
    let active = true;
    const to = addDays(fromDate, dayCount);
    const qs = new URLSearchParams({ from: fromDate, to });

    Promise.all([
      apiRequest<CalendarResponse>(`/api/proxy/calendar?${qs}`),
      apiRequest<TodayDashboardResponse>("/api/proxy/dashboard/today"),
      apiRequest<Business[]>("/api/proxy/businesses"),
    ])
      .then(([calData, dashData, bizData]) => {
        if (!active) return;
        setCalendar(calData);
        setDashboard(dashData);
        setBusinesses(bizData);
        setError(null);
      })
      .catch((err) => {
        if (!active) return;
        if (err instanceof ApiClientError && err.status === 401) {
          router.replace("/login");
          return;
        }
        setError(err instanceof ApiClientError ? err.message : "Takvim yüklenemedi.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });

    return () => {
      active = false;
    };
  }, [dayCount, fromDate, router]);

  async function refresh() {
    try {
      await fetchAll(fromDate, dayCount);
    } catch (err) {
      if (err instanceof ApiClientError && err.status === 401) {
        router.replace("/login");
        return;
      }
      setError(err instanceof ApiClientError ? err.message : "Takvim yenilenemedi.");
    }
  }

  async function handleLogout() {
    await apiRequest("/api/auth/logout", { method: "POST" }).catch(() => {});
    router.replace("/login");
    router.refresh();
  }

  const properties = calendar?.properties ?? [];
  const reservations = calendar?.reservations ?? [];

  function openNewReservation() {
    setQuickHoldCtx({
      property: properties[0] ?? null,
      checkIn: todayIstanbul(),
      checkOut: addDays(todayIstanbul(), 2),
      key: Date.now(),
    });
  }

  return (
    <div className="min-h-dvh bg-[#FAFAF9] flex flex-col">
      <DesktopTopNav
        onNewReservation={openNewReservation}
        onOpenManage={() => setManageOpen(true)}
      />

      {/* Mobile Slim Brand Top Header */}
      <header className="lg:hidden sticky top-0 z-30 bg-white border-b border-[#E7E5E4] px-3 h-[52px] flex items-center justify-between gap-2">
        <span className="text-lg font-extrabold tracking-tight text-[#14532D]">Villagov</span>
        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => setManageOpen(true)}
            aria-label="Tesisler"
            className="w-9 h-9 rounded-lg border border-[#E7E5E4] bg-white text-[#57534E] flex items-center justify-center cursor-pointer"
          >
            <Building2 size={17} />
          </button>
          <button
            type="button"
            onClick={handleLogout}
            aria-label="Çıkış Yap"
            className="w-9 h-9 rounded-lg border border-[#E7E5E4] bg-white text-[#57534E] flex items-center justify-center cursor-pointer"
          >
            <LogOut size={17} />
          </button>
        </div>
      </header>

      <main className="flex-1 w-full max-w-[1440px] mx-auto px-3 lg:px-6 py-3 lg:py-5 pb-[80px] lg:pb-8 space-y-3">
        <TodaySummaryStrip dashboard={dashboard} />

        {error && (
          <div
            role="alert"
            className="rounded-xl border border-red-300 bg-red-50 px-3.5 py-2.5 text-sm text-red-800"
          >
            {error}
          </div>
        )}

        {loading && !calendar ? (
          <div className="bg-white border border-[#E7E5E4] rounded-xl py-16 text-center text-sm text-[#57534E]">
            Takvim yükleniyor...
          </div>
        ) : properties.length === 0 ? (
          <div className="bg-white border border-[#E7E5E4] rounded-xl px-6 py-12 text-center space-y-4">
            <div>
              <h2 className="text-base font-bold text-[#1C1917]">Henüz villa veya bungalov eklenmemiş</h2>
              <p className="text-xs text-[#57534E] mt-1 max-w-sm mx-auto">
                Takvimi kullanmaya başlamak için ilk tesisinizi ekleyin.
              </p>
            </div>
            <Button onClick={() => setManageOpen(true)}>
              <Plus size={16} />
              <span>İlk Villayı Ekle</span>
            </Button>
          </div>
        ) : (
          <TapeChartGrid
            fromDate={fromDate}
            dayCount={dayCount}
            properties={properties}
            reservations={reservations}
            onShiftWindow={(delta) => setFromDate((prev) => addDays(prev, delta))}
            onJumpToday={() => setFromDate(todayIstanbul())}
            onTapEmptyCell={(prop, day) =>
              setQuickHoldCtx({ property: prop, checkIn: day, key: Date.now() })
            }
            onTapReservation={(res, prop) =>
              setDetailCtx({ reservation: res, property: prop, key: Date.now() })
            }
          />
        )}
      </main>

      <MobileBottomNav onNewReservation={openNewReservation} />

      {/* Quick Hold Drawer (Base UI) */}
      {quickHoldCtx && (
        <QuickHoldDrawer
          key={quickHoldCtx.key}
          open={Boolean(quickHoldCtx)}
          onOpenChange={(open) => {
            if (!open) setQuickHoldCtx(null);
          }}
          properties={properties}
          initialProperty={quickHoldCtx.property}
          initialCheckIn={quickHoldCtx.checkIn}
          initialCheckOut={quickHoldCtx.checkOut}
          onCreated={refresh}
        />
      )}

      {/* Deposit Payment / Detail Drawer (Base UI) */}
      {detailCtx && (
        <DepositPaymentDrawer
          key={detailCtx.key}
          open={Boolean(detailCtx)}
          onOpenChange={(open) => {
            if (!open) setDetailCtx(null);
          }}
          reservation={detailCtx.reservation}
          property={detailCtx.property}
          onChanged={refresh}
          onRecreateHold={(prop, checkIn, checkOut) =>
            setQuickHoldCtx({ property: prop, checkIn, checkOut, key: Date.now() })
          }
        />
      )}

      {/* Properties / Businesses Sheet */}
      <ManageEntitiesSheet
        open={manageOpen}
        businesses={businesses}
        properties={properties}
        onClose={() => setManageOpen(false)}
        onSaved={async () => {
          await refresh();
        }}
        onLogout={handleLogout}
      />
    </div>
  );
}
