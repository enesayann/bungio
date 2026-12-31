"use client";

import { useCallback, useEffect, useState, useSyncExternalStore } from "react";
import { useRouter } from "next/navigation";
import { Building2, Lock, LogOut, MessageCircle, Plus, Search, Trash2, Undo2 } from "lucide-react";
import { AppDrawer } from "@/components/ui/drawer";
import { ApiClientError, apiRequest, generateIdempotencyKey } from "@/lib/api";
import {
  addDays,
  addMonths,
  diffDays,
  formatTrRange,
  monthEndExclusiveYmd,
  monthStartYmd,
  parseYmd,
  todayIstanbul,
} from "@/lib/dates";
import { shortGuestName } from "@/lib/format";
import { buildVillaMovedMessage, buildWaMeHref } from "@/lib/whatsapp";
import { useIsDesktop } from "@/hooks/useIsDesktop";
import { DesktopTopNav } from "@/components/layout/DesktopTopNav";
import { MobileBottomNav } from "@/components/layout/MobileBottomNav";
import { TodaySummaryStrip } from "@/components/calendar/TodaySummaryStrip";
import { TapeChartGrid } from "@/components/calendar/TapeChartGrid";
import { MobileCalendarShell } from "@/components/calendar/MobileCalendarShell";
import { VacancyFinderDrawer } from "@/components/calendar/VacancyFinderDrawer";
import { PendingHoldsDrawer } from "@/components/calendar/PendingHoldsDrawer";
import { QuickHoldDrawer } from "@/components/calendar/QuickHoldDrawer";
import {
  DepositPaymentDrawer,
  type MovedReservationInfo,
} from "@/components/calendar/DepositPaymentDrawer";
import { ManageEntitiesSheet } from "@/components/ManageEntitiesSheet";
import { Button } from "@/components/ui/button";
import type {
  AvailablePropertyOption,
  Business,
  CalendarResponse,
  HousekeepingStatus,
  Property,
  PropertyBlock,
  Reservation,
  TodayDashboardResponse,
} from "@/lib/types";

export function CalendarWorkspace() {
  const router = useRouter();
  const isDesktop = useIsDesktop();
  const initialToday = todayIstanbul();
  const initialParsed = parseYmd(initialToday);

  const origin = useSyncExternalStore(
    () => () => {},
    () => window.location.origin,
    () => ""
  );

  const [selectedBusinessId, setSelectedBusinessId] = useState("");
  const [fromDate, setFromDate] = useState(initialToday);
  const [selectedDate, setSelectedDate] = useState(initialToday);
  const [mobileMode, setMobileMode] = useState<"daily" | "monthly">("daily");
  const [mobileMonthYear, setMobileMonthYear] = useState(initialParsed.year);
  const [mobileMonthNum, setMobileMonthNum] = useState(initialParsed.month);
  const [mobilePropertyId, setMobilePropertyId] = useState("");

  const [businesses, setBusinesses] = useState<Business[]>([]);
  const [allProperties, setAllProperties] = useState<Property[]>([]);
  const [calendar, setCalendar] = useState<CalendarResponse | null>(null);
  const [dashboard, setDashboard] = useState<TodayDashboardResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [manageOpen, setManageOpen] = useState(false);
  const [vacancyKey, setVacancyKey] = useState<number | null>(null);
  const [pendingHoldsOpen, setPendingHoldsOpen] = useState(false);
  const [movedInfo, setMovedInfo] = useState<MovedReservationInfo | null>(null);
  const [undoBusy, setUndoBusy] = useState(false);

  const [quickHoldCtx, setQuickHoldCtx] = useState<{
    property: Property | null;
    checkIn: string;
    checkOut?: string;
    guestCount?: string;
    totalAmountTry?: number;
    key: number;
  } | null>(null);
  const [detailCtx, setDetailCtx] = useState<{
    reservation: Reservation;
    property: Property | null;
    key: number;
  } | null>(null);
  const [blockCtx, setBlockCtx] = useState<{
    block: PropertyBlock;
    property: Property;
  } | null>(null);
  const [blockBusy, setBlockBusy] = useState(false);
  const [confirmDeleteBlock, setConfirmDeleteBlock] = useState(false);

  const getQueryWindow = useCallback(() => {
    // Always fetch 1 day before visible start so morning checkout-only stays on the first day appear cleanly
    if (isDesktop) {
      return { from: addDays(fromDate, -1), to: addDays(fromDate, 14) };
    }
    if (mobileMode === "monthly") {
      return {
        from: addDays(monthStartYmd(mobileMonthYear, mobileMonthNum), -1),
        to: monthEndExclusiveYmd(mobileMonthYear, mobileMonthNum),
      };
    }
    return { from: addDays(fromDate, -1), to: addDays(fromDate, 14) };
  }, [fromDate, isDesktop, mobileMode, mobileMonthNum, mobileMonthYear]);

  const fetchStatic = useCallback(async () => {
    const [dashData, bizData, allPropsData] = await Promise.all([
      apiRequest<TodayDashboardResponse>("/api/proxy/dashboard/today"),
      apiRequest<Business[]>("/api/proxy/businesses"),
      apiRequest<Property[]>("/api/proxy/properties?activeOnly=false"),
    ]);
    setDashboard(dashData);
    setBusinesses(bizData);
    setAllProperties(allPropsData);
  }, []);

  const fetchCalendar = useCallback(async () => {
    const win = getQueryWindow();
    const qs = new URLSearchParams({ from: win.from, to: win.to });
    if (selectedBusinessId) qs.set("businessId", selectedBusinessId);
    const calData = await apiRequest<CalendarResponse>(`/api/proxy/calendar?${qs}`);
    setCalendar(calData);
    if (calData.properties.length > 0) {
      setMobilePropertyId((prev) =>
        calData.properties.some((p) => p.id === prev) ? prev : calData.properties[0].id
      );
    }
    setError(null);
  }, [getQueryWindow, selectedBusinessId]);

  const fetchAll = useCallback(async () => {
    await Promise.all([fetchCalendar(), fetchStatic()]);
  }, [fetchCalendar, fetchStatic]);

  // Fetch businesses, all properties, and today's dashboard once on mount (refreshed on mutations)
  useEffect(() => {
    let active = true;
    Promise.all([
      apiRequest<TodayDashboardResponse>("/api/proxy/dashboard/today"),
      apiRequest<Business[]>("/api/proxy/businesses"),
      apiRequest<Property[]>("/api/proxy/properties?activeOnly=false"),
    ])
      .then(([dashData, bizData, allPropsData]) => {
        if (!active) return;
        setDashboard(dashData);
        setBusinesses(bizData);
        setAllProperties(allPropsData);
      })
      .catch((err) => {
        if (!active) return;
        if (err instanceof ApiClientError && err.status === 401) {
          router.replace("/login");
        }
      });
    return () => {
      active = false;
    };
  }, [router]);

  // Date/view/business navigation only fetches /api/proxy/calendar (1 request instead of 4)
  useEffect(() => {
    let active = true;
    const win = getQueryWindow();
    const qs = new URLSearchParams({ from: win.from, to: win.to });
    if (selectedBusinessId) qs.set("businessId", selectedBusinessId);

    apiRequest<CalendarResponse>(`/api/proxy/calendar?${qs}`)
      .then((calData) => {
        if (!active) return;
        setCalendar(calData);
        if (calData.properties.length > 0) {
          setMobilePropertyId((prev) =>
            calData.properties.some((p) => p.id === prev) ? prev : calData.properties[0].id
          );
        }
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
  }, [getQueryWindow, router, selectedBusinessId]);

  // Auto-hide 10-second move Undo bar
  useEffect(() => {
    if (!movedInfo) return;
    const t = setTimeout(() => setMovedInfo(null), 10_000);
    return () => clearTimeout(t);
  }, [movedInfo]);

  async function refresh() {
    try {
      await fetchAll();
    } catch (err) {
      if (err instanceof ApiClientError && err.status === 401) {
        router.replace("/login");
        return;
      }
      setError(err instanceof ApiClientError ? err.message : "Takvim yenilenemedi.");
    }
  }

  async function handleUndoMove() {
    if (!movedInfo || undoBusy) return;
    setUndoBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/reservations/${movedInfo.reservationId}/move`, {
        method: "POST",
        body: { targetPropertyId: movedInfo.previousPropertyId },
        idempotencyKey: generateIdempotencyKey("undo"),
      });
      setMovedInfo(null);
      await refresh();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Geri alma başarısız.");
    } finally {
      setUndoBusy(false);
    }
  }

  async function handleLogout() {
    await apiRequest("/api/auth/logout", { method: "POST" }).catch(() => {});
    router.replace("/login");
    router.refresh();
  }

  async function handleHousekeepingChange(prop: Property, nextStatus: HousekeepingStatus) {
    setError(null);
    try {
      await apiRequest(`/api/proxy/properties/${prop.id}/housekeeping`, {
        method: "PATCH",
        body: { status: nextStatus },
      });
      await fetchCalendar();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Temizlik durumu güncellenemedi.");
    }
  }

  async function handleDeleteBlock() {
    if (!blockCtx || blockBusy) return;
    setBlockBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/blocks/${blockCtx.block.id}`, { method: "DELETE" });
      setBlockCtx(null);
      setConfirmDeleteBlock(false);
      await refresh();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Kapama kaydı silinemedi.");
    } finally {
      setBlockBusy(false);
    }
  }

  const properties = calendar?.properties ?? [];
  const reservations = calendar?.reservations ?? [];
  const blocks = calendar?.blocks ?? [];
  const needsCleaningCount = properties.filter(
    (p) => p.active && p.housekeepingStatus === "NEEDS_CLEANING"
  ).length;

  function handleSelectFromVacancy(
    option: AvailablePropertyOption,
    checkIn: string,
    checkOut: string
  ) {
    const matched: Property =
      allProperties.find((p) => p.id === option.id) ??
      properties.find((p) => p.id === option.id) ?? {
        id: option.id,
        businessId: option.businessId,
        businessName: option.businessName,
        code: option.code,
        slug: option.code.toLowerCase(),
        name: option.name,
        district: option.district,
        maxGuests: option.maxGuests,
        nightlyRateTry: option.nightlyRateTry,
        depositRatio: 0.3,
        active: true,
        description: null,
        coverImageUrl: null,
        createdAt: "",
      };
    setVacancyKey(null);
    setQuickHoldCtx({
      property: matched,
      checkIn,
      checkOut,
      guestCount: "",
      totalAmountTry: option.suggestedTotalTry,
      key: Date.now(),
    });
  }

  const showBusinessSwitcher = businesses.length >= 2;
  const movedWaHref = movedInfo
    ? buildWaMeHref(
        movedInfo.guestPhone,
        buildVillaMovedMessage({
          guestName: movedInfo.guestName,
          oldPropertyName: movedInfo.previousPropertyName,
          newPropertyName: movedInfo.targetPropertyName,
          checkIn: movedInfo.checkIn,
          checkOut: movedInfo.checkOut,
          publicUrl: `${origin}/r/${movedInfo.publicToken}`,
        })
      )
    : "#";

  return (
    <div className="min-h-dvh bg-[#FAFAF9] flex flex-col">
      <DesktopTopNav
        onNewReservation={() => setVacancyKey(Date.now())}
        onOpenManage={() => setManageOpen(true)}
      />

      {/* Mobile Slim Brand Top Header (shows business switcher ONLY if 2+ businesses exist) */}
      <header className="lg:hidden sticky top-0 z-30 bg-white border-b border-[#E7E5E4] px-3 h-[54px] flex items-center justify-between gap-2">
        {showBusinessSwitcher ? (
          <select
            aria-label="İşletme seç"
            value={selectedBusinessId}
            onChange={(e) => setSelectedBusinessId(e.target.value)}
            style={{ fontSize: "14px" }}
            className="flex-1 min-w-0 h-[38px] rounded-lg border border-[#D6D3D1] bg-white px-2.5 font-bold text-[#14532D] focus:outline-none focus:ring-2 focus:ring-[#14532D]"
          >
            <option value="">Tüm İşletmeler</option>
            {businesses.map((b) => (
              <option key={b.id} value={b.id}>
                {b.name}
              </option>
            ))}
          </select>
        ) : (
          <span className="text-lg font-extrabold tracking-tight text-[#14532D] truncate">
            {businesses[0]?.name || "Villagov"}
          </span>
        )}

        <div className="flex items-center gap-1.5 shrink-0">
          <button
            type="button"
            onClick={() => setVacancyKey(Date.now())}
            className="min-h-[38px] px-2.5 rounded-lg border border-[#14532D] bg-[#DCFCE7]/40 text-[#14532D] text-xs font-bold inline-flex items-center gap-1 cursor-pointer"
          >
            <Search size={14} />
            <span>Boş Bak</span>
          </button>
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

      <main className="flex-1 w-full max-w-[1440px] mx-auto px-3 lg:px-6 py-3 lg:py-5 pb-[88px] lg:pb-8 space-y-3">
        {/* Desktop optional business switcher + Boş Bak shortcut above summary strip */}
        <div className="flex flex-wrap items-center gap-2">
          <div className="flex-1 min-w-0">
            <TodaySummaryStrip
              dashboard={dashboard}
              needsCleaningCount={needsCleaningCount}
              onOpenPendingHolds={() => setPendingHoldsOpen(true)}
            />
          </div>

          {showBusinessSwitcher && (
            <select
              aria-label="İşletme filtresi"
              value={selectedBusinessId}
              onChange={(e) => setSelectedBusinessId(e.target.value)}
              className="hidden lg:block min-h-[38px] rounded-xl border border-[#D6D3D1] bg-white px-3 text-xs font-bold text-[#1C1917]"
            >
              <option value="">Tüm İşletmeler</option>
              {businesses.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.name}
                </option>
              ))}
            </select>
          )}

          <button
            type="button"
            onClick={() => setVacancyKey(Date.now())}
            className="hidden lg:inline-flex min-h-[38px] px-3.5 rounded-xl border border-[#14532D] bg-white hover:bg-[#DCFCE7]/40 text-xs font-bold text-[#14532D] items-center gap-1.5 cursor-pointer"
          >
            <Search size={14} />
            <span>Boş Bak</span>
          </button>
        </div>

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
          <>
            <div className="hidden lg:block">
              <TapeChartGrid
                fromDate={fromDate}
                dayCount={14}
                properties={properties}
                reservations={reservations}
                blocks={blocks}
                onShiftWindow={(delta) => setFromDate((prev) => addDays(prev, delta))}
                onJumpToday={() => setFromDate(todayIstanbul())}
                onTapEmptyCell={(prop, day) =>
                  setQuickHoldCtx({ property: prop, checkIn: day, key: Date.now() })
                }
                onTapReservation={(res, prop) =>
                  setDetailCtx({ reservation: res, property: prop, key: Date.now() })
                }
                onTapBlock={(block, prop) => {
                  setConfirmDeleteBlock(false);
                  setBlockCtx({ block, property: prop });
                }}
                onHousekeepingChange={(prop, next) => void handleHousekeepingChange(prop, next)}
              />
            </div>

            <div className="lg:hidden">
              <MobileCalendarShell
                mode={mobileMode}
                onChangeMode={setMobileMode}
                fromDate={fromDate}
                selectedDate={selectedDate}
                monthYear={mobileMonthYear}
                monthNum={mobileMonthNum}
                selectedPropertyId={mobilePropertyId}
                properties={properties}
                reservations={reservations}
                blocks={blocks}
                onSelectDate={setSelectedDate}
                onShiftWeek={(delta) => {
                  setFromDate((prev) => addDays(prev, delta));
                  setSelectedDate((prev) => addDays(prev, delta));
                }}
                onJumpToday={() => {
                  const td = todayIstanbul();
                  setFromDate(td);
                  setSelectedDate(td);
                }}
                onSelectProperty={setMobilePropertyId}
                onShiftMonth={(delta) => {
                  const next = addMonths(mobileMonthYear, mobileMonthNum, delta);
                  setMobileMonthYear(next.year);
                  setMobileMonthNum(next.month);
                }}
                onOpenQuickHold={(prop, day, suggestedCheckOut) =>
                  setQuickHoldCtx({
                    property: prop,
                    checkIn: day,
                    checkOut: suggestedCheckOut,
                    key: Date.now(),
                  })
                }
                onOpenReservation={(res, prop) =>
                  setDetailCtx({ reservation: res, property: prop, key: Date.now() })
                }
                onTapBlock={(block, prop) => {
                  setConfirmDeleteBlock(false);
                  setBlockCtx({ block, property: prop });
                }}
                onHousekeepingChange={(prop, next) => void handleHousekeepingChange(prop, next)}
              />
            </div>
          </>
        )}
      </main>

      {/* 10-second Undo + Notify Guest via WhatsApp Bar after Moving */}
      {movedInfo && (
        <div className="fixed bottom-[74px] lg:bottom-4 left-3 right-3 lg:left-1/2 lg:right-auto lg:-translate-x-1/2 lg:min-w-[440px] z-40 rounded-xl bg-[#1C1917] text-white px-3.5 py-2.5 flex flex-wrap items-center justify-between gap-2">
          <div className="text-xs leading-snug min-w-0 truncate">
            <strong>{shortGuestName(movedInfo.guestName)}</strong> →{" "}
            <strong>{movedInfo.targetPropertyName}</strong>
          </div>
          <div className="flex items-center gap-1.5 shrink-0">
            <a
              href={movedWaHref}
              target="_blank"
              rel="noopener noreferrer"
              className="min-h-[36px] px-2.5 rounded-lg bg-[#14532D] hover:bg-[#166534] text-white text-[11px] font-bold inline-flex items-center gap-1"
            >
              <MessageCircle size={13} />
              <span>Bildir (WA)</span>
            </a>
            <button
              type="button"
              disabled={undoBusy}
              onClick={handleUndoMove}
              className="min-h-[36px] px-2.5 rounded-lg bg-[#FEF3C7] text-[#92400E] text-[11px] font-bold inline-flex items-center gap-1 cursor-pointer"
            >
              <Undo2 size={13} />
              <span>Geri Al</span>
            </button>
          </div>
        </div>
      )}

      {/* Center + Yeni now opens 2-step VacancyFinderDrawer */}
      <MobileBottomNav onNewReservation={() => setVacancyKey(Date.now())} />

      {/* Vacancy Finder Drawer ("Boş Bak" / "+ Yeni") — fresh mount on open so todayIstanbul() is always current */}
      {vacancyKey !== null && (
        <VacancyFinderDrawer
          key={vacancyKey}
          open={true}
          onOpenChange={(open) => {
            if (!open) setVacancyKey(null);
          }}
          businessId={selectedBusinessId || undefined}
          onSelectForHold={handleSelectFromVacancy}
        />
      )}

      {/* Pending Holds Urgency Drawer — receives allProperties so villa names never fall back when filtered */}
      <PendingHoldsDrawer
        open={pendingHoldsOpen}
        onOpenChange={setPendingHoldsOpen}
        holds={dashboard?.activeHolds ?? []}
        properties={allProperties.length > 0 ? allProperties : properties}
        onOpenPayment={(res, prop) => {
          setPendingHoldsOpen(false);
          setDetailCtx({ reservation: res, property: prop, key: Date.now() });
        }}
        onChanged={refresh}
      />

      {/* Quick Hold Drawer */}
      {quickHoldCtx && (
        <QuickHoldDrawer
          key={quickHoldCtx.key}
          open={Boolean(quickHoldCtx)}
          onOpenChange={(open) => {
            if (!open) setQuickHoldCtx(null);
          }}
          properties={properties.filter((p) => p.active)}
          businesses={businesses}
          initialProperty={quickHoldCtx.property}
          initialCheckIn={quickHoldCtx.checkIn}
          initialCheckOut={quickHoldCtx.checkOut}
          initialGuestCount={quickHoldCtx.guestCount}
          initialTotalTry={quickHoldCtx.totalAmountTry}
          onCreated={refresh}
        />
      )}

      {/* Deposit Payment / Detail / Move Drawer */}
      {detailCtx && (
        <DepositPaymentDrawer
          key={detailCtx.key}
          open={Boolean(detailCtx)}
          onOpenChange={(open) => {
            if (!open) setDetailCtx(null);
          }}
          reservation={detailCtx.reservation}
          property={detailCtx.property}
          businesses={businesses}
          onChanged={refresh}
          onMoved={(info) => setMovedInfo(info)}
          onRecreateHold={(prop, checkIn, checkOut) =>
            setQuickHoldCtx({ property: prop, checkIn, checkOut, key: Date.now() })
          }
        />
      )}

      {/* Block Inspect / Delete Drawer */}
      <AppDrawer
        open={Boolean(blockCtx)}
        onOpenChange={(open) => {
          if (!open) {
            setBlockCtx(null);
            setConfirmDeleteBlock(false);
          }
        }}
        title={blockCtx?.block.source === "ICAL" ? "Dış Takvim Kapaması" : "Tarih Kapaması"}
        subtitle={
          blockCtx
            ? `${blockCtx.property.name} · ${formatTrRange(blockCtx.block.startDate, blockCtx.block.endDate)}`
            : undefined
        }
        footer={
          blockCtx && !confirmDeleteBlock ? (
            <Button
              variant="outline"
              size="lg"
              onClick={() => setConfirmDeleteBlock(true)}
              className="w-full border-red-200 text-red-700 hover:bg-red-50"
            >
              <Trash2 size={16} />
              <span>Tarihi Tekrar Aç</span>
            </Button>
          ) : blockCtx ? (
            <div className="grid grid-cols-2 gap-2">
              <Button
                variant="outline"
                size="lg"
                disabled={blockBusy}
                onClick={() => setConfirmDeleteBlock(false)}
              >
                Vazgeç
              </Button>
              <Button
                variant="danger"
                size="lg"
                disabled={blockBusy}
                onClick={() => void handleDeleteBlock()}
              >
                {blockBusy ? "Siliniyor..." : "Evet, Aç"}
              </Button>
            </div>
          ) : null
        }
      >
        {blockCtx && (
          <div className="space-y-3 text-sm">
            <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] p-3.5 space-y-1.5">
              <div className="inline-flex items-center gap-1.5 text-xs font-bold text-[#44403C]">
                <Lock size={13} />
                <span>{blockCtx.block.source === "ICAL" ? "Airbnb / Booking (iCal)" : "Bakım / Özel Kapama"}</span>
              </div>
              <div className="font-semibold text-[#1C1917]">{blockCtx.block.reason}</div>
              <div className="text-xs text-[#57534E] tabular-nums">
                {formatTrRange(blockCtx.block.startDate, blockCtx.block.endDate)} (
                {Math.max(1, diffDays(blockCtx.block.startDate, blockCtx.block.endDate))} gece)
              </div>
            </div>
            {blockCtx.block.source === "ICAL" && (
              <p className="text-xs text-[#57534E] leading-relaxed">
                Bu kayıt dış takvim bağlantısından geldi. Sadece buradan kaldırırsanız, karşı tarafta
                hâlâ kapalıysa bir sonraki eşitlemede tekrar eklenir.
              </p>
            )}
          </div>
        )}
      </AppDrawer>

      {/* Properties / Businesses Sheet */}
      <ManageEntitiesSheet
        open={manageOpen}
        businesses={businesses}
        properties={allProperties.length > 0 ? allProperties : properties}
        onClose={() => setManageOpen(false)}
        onSaved={async () => {
          await refresh();
        }}
        onLogout={handleLogout}
      />
    </div>
  );
}
