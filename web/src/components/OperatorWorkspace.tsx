"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { useRouter } from "next/navigation";
import { AlertTriangle, Undo2 } from "lucide-react";
import { ApiClientError, apiRequest, generateIdempotencyKey } from "@/lib/api";
import {
  addDays,
  addMonths,
  formatDateRangeTr,
  monthEndExclusiveYmd,
  monthStartYmd,
  parseYmd,
  todayIstanbul,
} from "@/lib/dates";
import { shortGuestName } from "@/lib/format";
import type {
  AvailablePropertyOption,
  Business,
  CalendarResponse,
  MoveOptionsResponse,
  MoveTargetOption,
  Property,
  Reservation,
} from "@/lib/types";
import { TopBar } from "@/components/TopBar";
import { AppSidebar } from "@/components/AppSidebar";
import { CalendarFilterBar, EMPTY_FILTERS, type CalendarFilters } from "@/components/CalendarFilterBar";
import { TimelineCalendar } from "@/components/TimelineCalendar";
import { MonthlyCalendar } from "@/components/MonthlyCalendar";
import { AvailableFinderSheet } from "@/components/AvailableFinderSheet";
import { CreateReservationSheet } from "@/components/CreateReservationSheet";
import { ReservationDetailSheet } from "@/components/ReservationDetailSheet";
import { ManageEntitiesSheet } from "@/components/ManageEntitiesSheet";
import { BottomSheet } from "@/components/BottomSheet";

export function OperatorWorkspace() {
  const router = useRouter();
  const initialToday = todayIstanbul();
  const initialParsed = parseYmd(initialToday);

  const [businesses, setBusinesses] = useState<Business[]>([]);
  const [selectedBusinessId, setSelectedBusinessId] = useState("");
  const [viewMode, setViewMode] = useState<"timeline" | "monthly">("timeline");

  const [timelineFrom, setTimelineFrom] = useState(initialToday);
  const [dayCount, setDayCount] = useState<14 | 30>(14);
  const [density, setDensity] = useState<"compact" | "comfortable">("compact");
  const [monthYear, setMonthYear] = useState(initialParsed.year);
  const [monthNum, setMonthNum] = useState(initialParsed.month);
  const [monthlyPropertyId, setMonthlyPropertyId] = useState("");
  const [filters, setFilters] = useState<CalendarFilters>(EMPTY_FILTERS);

  const [calendar, setCalendar] = useState<CalendarResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  // Sheets
  const [finderOpen, setFinderOpen] = useState(false);
  const [manageOpen, setManageOpen] = useState(false);
  const [createCtx, setCreateCtx] = useState<{
    property: Property | null;
    checkIn: string;
    checkOut?: string;
    key: number;
  } | null>(null);
  const [detailCtx, setDetailCtx] = useState<{ reservation: Reservation; property: Property | null } | null>(
    null
  );

  // Move flow
  const [moveContext, setMoveContext] = useState<{
    reservation: Reservation;
    options: MoveOptionsResponse;
  } | null>(null);
  const [moveConfirmTarget, setMoveConfirmTarget] = useState<MoveTargetOption | null>(null);
  const [moveBusy, setMoveBusy] = useState(false);
  const [undoState, setUndoState] = useState<{
    reservationId: string;
    guestName: string;
    previousPropertyId: string;
    previousPropertyName: string;
    targetPropertyName: string;
  } | null>(null);

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    setTimeout(() => {
      setToast((cur) => (cur === msg ? null : cur));
    }, 3500);
  }, []);

  const loadBusinesses = useCallback(async () => {
    const list = await apiRequest<Business[]>("/api/proxy/businesses");
    setBusinesses(list);
    return list;
  }, []);

  const loadCalendar = useCallback(
    async (
      bizId: string,
      mode: "timeline" | "monthly",
      tFrom: string,
      dCount: 14 | 30,
      y: number,
      m: number
    ) => {
      const from = mode === "timeline" ? tFrom : monthStartYmd(y, m);
      const to = mode === "timeline" ? addDays(tFrom, dCount) : monthEndExclusiveYmd(y, m);
      const qs = new URLSearchParams({ from, to });
      if (bizId) qs.set("businessId", bizId);
      const data = await apiRequest<CalendarResponse>(`/api/proxy/calendar?${qs}`);
      setCalendar(data);
      if (data.properties.length > 0) {
        setMonthlyPropertyId((prev) =>
          data.properties.some((p) => p.id === prev) ? prev : data.properties[0].id
        );
      }
      return data;
    },
    []
  );

  const refreshAll = useCallback(
    async (overrideBizId?: string) => {
      setLoading(true);
      setError(null);
      try {
        const bizId = overrideBizId !== undefined ? overrideBizId : selectedBusinessId;
        await Promise.all([
          loadBusinesses(),
          loadCalendar(bizId, viewMode, timelineFrom, dayCount, monthYear, monthNum),
        ]);
      } catch (err) {
        if (err instanceof ApiClientError && err.status === 401) {
          router.replace("/login");
          return;
        }
        setError(err instanceof ApiClientError ? err.message : "Takvim yüklenemedi.");
      } finally {
        setLoading(false);
      }
    },
    [dayCount, loadBusinesses, loadCalendar, monthNum, monthYear, router, selectedBusinessId, timelineFrom, viewMode]
  );

  useEffect(() => {
    let active = true;
    const from = viewMode === "timeline" ? timelineFrom : monthStartYmd(monthYear, monthNum);
    const to =
      viewMode === "timeline"
        ? addDays(timelineFrom, dayCount)
        : monthEndExclusiveYmd(monthYear, monthNum);
    const qs = new URLSearchParams({ from, to });
    if (selectedBusinessId) qs.set("businessId", selectedBusinessId);

    Promise.all([
      apiRequest<Business[]>("/api/proxy/businesses"),
      apiRequest<CalendarResponse>(`/api/proxy/calendar?${qs}`),
    ])
      .then(([bizList, calData]) => {
        if (!active) return;
        setBusinesses(bizList);
        setCalendar(calData);
        setError(null);
        if (calData.properties.length > 0) {
          setMonthlyPropertyId((prev) =>
            calData.properties.some((p) => p.id === prev) ? prev : calData.properties[0].id
          );
        }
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
  }, [dayCount, monthNum, monthYear, router, selectedBusinessId, timelineFrom, viewMode]);

  // Auto-hide 10-second Undo bar
  useEffect(() => {
    if (!undoState) return;
    const t = setTimeout(() => setUndoState(null), 10_000);
    return () => clearTimeout(t);
  }, [undoState]);

  const rawProperties = useMemo(() => calendar?.properties ?? [], [calendar]);
  const rawReservations = useMemo(() => calendar?.reservations ?? [], [calendar]);

  // Apply non-destructive client filters (keep Move Mode unfiltered so all eligible targets appear)
  const { visibleProperties, visibleReservations } = useMemo(() => {
    if (moveContext) {
      return { visibleProperties: rawProperties, visibleReservations: rawReservations };
    }
    const q = filters.query.trim().toLocaleLowerCase("tr-TR");
    const filteredRes = rawReservations.filter((r) => {
      if (filters.channel && r.channel !== filters.channel) return false;
      if (filters.status && r.status !== filters.status) return false;
      if (filters.onlyPendingHold && r.status !== "HOLD") return false;
      return true;
    });

    const props = rawProperties.filter((p) => {
      if (filters.minGuests > 0 && p.maxGuests < filters.minGuests) return false;

      if (q) {
        const nameMatch =
          p.name.toLocaleLowerCase("tr-TR").includes(q) ||
          p.businessName.toLocaleLowerCase("tr-TR").includes(q);
        const guestMatch = rawReservations.some(
          (r) => r.propertyId === p.id && r.guestName.toLocaleLowerCase("tr-TR").includes(q)
        );
        if (!nameMatch && !guestMatch) return false;
      }

      if (filters.channel || filters.status || filters.onlyPendingHold) {
        if (!filteredRes.some((r) => r.propertyId === p.id)) return false;
      }

      if (filters.onlyWithGap && viewMode === "timeline") {
        // Show properties that have at least 1 free night inside the current timeline window
        const propActive = rawReservations.filter(
          (r) => r.propertyId === p.id && r.status !== "CANCELLED" && r.status !== "EXPIRED"
        );
        let hasFreeNight = false;
        for (let i = 0; i < dayCount; i++) {
          const d = addDays(timelineFrom, i);
          const occupied = propActive.some((r) => r.checkIn <= d && d < r.checkOut);
          if (!occupied) {
            hasFreeNight = true;
            break;
          }
        }
        if (!hasFreeNight) return false;
      }

      return true;
    });

    return { visibleProperties: props, visibleReservations: filteredRes };
  }, [dayCount, filters, moveContext, rawProperties, rawReservations, timelineFrom, viewMode]);

  async function handleLogout() {
    await apiRequest("/api/auth/logout", { method: "POST" }).catch(() => {});
    router.replace("/login");
    router.refresh();
  }

  async function handleStartMove(reservation: Reservation) {
    setError(null);
    try {
      const options = await apiRequest<MoveOptionsResponse>(
        `/api/proxy/reservations/${reservation.id}/move-options`
      );
      if (options.options.length === 0) {
        showToast("Aynı işletmede bu tarihlerde boş başka bungalov yok.");
        return;
      }
      setDetailCtx(null);
      setViewMode("timeline");
      if (reservation.checkIn < timelineFrom || reservation.checkOut > addDays(timelineFrom, dayCount)) {
        setTimelineFrom(reservation.checkIn);
      }
      setMoveContext({ reservation, options });
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Taşıma seçenekleri yüklenemedi.");
    }
  }

  async function confirmMove() {
    if (!moveContext || !moveConfirmTarget || moveBusy) return;
    setMoveBusy(true);
    setError(null);
    try {
      const res = moveContext.reservation;
      const sourceName = moveContext.options.currentPropertyName;
      const sourceId = moveContext.options.currentPropertyId;
      await apiRequest(`/api/proxy/reservations/${res.id}/move`, {
        method: "POST",
        body: { targetPropertyId: moveConfirmTarget.propertyId },
        idempotencyKey: generateIdempotencyKey("move"),
      });
      setMoveConfirmTarget(null);
      setMoveContext(null);
      setUndoState({
        reservationId: res.id,
        guestName: res.guestName,
        previousPropertyId: sourceId,
        previousPropertyName: sourceName,
        targetPropertyName: moveConfirmTarget.name,
      });
      await refreshAll();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Rezervasyon taşınamadı.");
      setMoveConfirmTarget(null);
    } finally {
      setMoveBusy(false);
    }
  }

  async function handleUndoMove() {
    if (!undoState || moveBusy) return;
    setMoveBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/reservations/${undoState.reservationId}/move`, {
        method: "POST",
        body: { targetPropertyId: undoState.previousPropertyId },
        idempotencyKey: generateIdempotencyKey("undo"),
      });
      setUndoState(null);
      showToast("Taşıma geri alındı.");
      await refreshAll();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Geri alma başarısız.");
    } finally {
      setMoveBusy(false);
    }
  }

  function handleFinderPick(option: AvailablePropertyOption, checkIn: string, checkOut: string) {
    const matchedProp: Property =
      rawProperties.find((p) => p.id === option.id) ?? {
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
    setFinderOpen(false);
    setCreateCtx({ property: matchedProp, checkIn, checkOut, key: Date.now() });
  }

  function openNewReservationFromToolbar() {
    const defaultProp = visibleProperties[0] ?? rawProperties[0] ?? null;
    if (!defaultProp) {
      showToast("Önce bir bungalov veya villa ekleyin.");
      return;
    }
    setCreateCtx({
      property: defaultProp,
      checkIn: todayIstanbul(),
      checkOut: addDays(todayIstanbul(), 2),
      key: Date.now(),
    });
  }

  return (
    <div className="min-h-dvh bg-[#fafaf9] flex">
      {/* Desktop Left Sidebar */}
      <AppSidebar
        onOpenManage={() => setManageOpen(true)}
        onOpenFinder={() => setFinderOpen(true)}
        onLogout={handleLogout}
      />

      {/* Main Column */}
      <div className="flex-1 min-w-0 flex flex-col pb-16 lg:pb-6">
        {/* Mobile TopBar (hidden on desktop where sidebar + toolbar take over) */}
        <div className="lg:hidden">
          <TopBar
            businesses={businesses}
            selectedBusinessId={selectedBusinessId}
            onSelectBusiness={(id) => {
              setSelectedBusinessId(id);
              setMoveContext(null);
            }}
            viewMode={viewMode}
            onChangeView={(mode) => {
              setViewMode(mode);
              if (mode === "monthly") setMoveContext(null);
            }}
            onOpenFinder={() => setFinderOpen(true)}
            onOpenManage={() => setManageOpen(true)}
            onLogout={handleLogout}
          />
        </div>

        {/* Desktop Compact Top Strip */}
        <div className="hidden lg:flex items-center justify-between gap-3 px-4 py-2.5 bg-white border-b border-[#e7e5e4] sticky top-0 z-30">
          <div className="flex items-center gap-2.5">
            <h1 className="text-base font-bold text-[#1c1917]">Takvim</h1>
            <select
              aria-label="İşletme seç"
              value={selectedBusinessId}
              onChange={(e) => {
                setSelectedBusinessId(e.target.value);
                setMoveContext(null);
              }}
              className="min-h-[38px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-xs font-semibold text-[#1c1917]"
            >
              <option value="">Tüm İşletmeler</option>
              {businesses.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.name}
                </option>
              ))}
            </select>
          </div>

          <div className="flex items-center gap-2">
            <div className="inline-flex rounded-md border border-[#d6d3d1] overflow-hidden">
              <button
                type="button"
                onClick={() => setViewMode("timeline")}
                className={`min-h-[38px] px-3 text-xs font-semibold ${
                  viewMode === "timeline"
                    ? "bg-[#14532d] text-white"
                    : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
                }`}
              >
                Çizelge
              </button>
              <button
                type="button"
                onClick={() => {
                  setViewMode("monthly");
                  setMoveContext(null);
                }}
                className={`min-h-[38px] px-3 text-xs font-semibold border-l border-[#d6d3d1] ${
                  viewMode === "monthly"
                    ? "bg-[#14532d] text-white"
                    : "bg-white text-[#44403c] hover:bg-[#f5f5f4]"
                }`}
              >
                Aylık
              </button>
            </div>
          </div>
        </div>

        <main className="px-3 lg:px-4 py-3 space-y-2.5 flex-1">
          {error && (
            <div
              role="alert"
              className="rounded-md border border-red-300 bg-red-50 px-3 py-2.5 text-sm text-red-800"
            >
              {error}
            </div>
          )}

          {viewMode === "timeline" && !moveContext && (
            <CalendarFilterBar
              filters={filters}
              totalProperties={rawProperties.length}
              visibleProperties={visibleProperties.length}
              onChange={setFilters}
            />
          )}

          {loading && !calendar ? (
            <div className="bg-white border border-[#e7e5e4] rounded-lg py-12 text-center text-sm text-[#57534e]">
              Takvim yükleniyor...
            </div>
          ) : viewMode === "timeline" ? (
            <TimelineCalendar
              fromDate={timelineFrom}
              dayCount={dayCount}
              density={density}
              properties={visibleProperties}
              reservations={visibleReservations}
              selectedReservationId={detailCtx?.reservation.id ?? null}
              moveContext={moveContext}
              onShiftWindow={(delta) => setTimelineFrom((prev) => addDays(prev, delta))}
              onJumpDate={(ymd) => setTimelineFrom(ymd)}
              onChangeDayCount={setDayCount}
              onChangeDensity={setDensity}
              onOpenNewReservation={openNewReservationFromToolbar}
              onTapEmptyDay={(prop, day) => setCreateCtx({ property: prop, checkIn: day, key: Date.now() })}
              onTapReservation={(res, prop) => setDetailCtx({ reservation: res, property: prop })}
              onSelectMoveTarget={(targetId) => {
                const target = moveContext?.options.options.find((o) => o.propertyId === targetId) ?? null;
                setMoveConfirmTarget(target);
              }}
              onCancelMoveMode={() => setMoveContext(null)}
            />
          ) : (
            <MonthlyCalendar
              year={monthYear}
              month={monthNum}
              properties={rawProperties}
              selectedPropertyId={monthlyPropertyId}
              reservations={rawReservations}
              onSelectProperty={setMonthlyPropertyId}
              onShiftMonth={(delta) => {
                const next = addMonths(monthYear, monthNum, delta);
                setMonthYear(next.year);
                setMonthNum(next.month);
              }}
              onTapEmptyDay={(prop, day) => setCreateCtx({ property: prop, checkIn: day, key: Date.now() })}
              onTapReservation={(res, prop) => setDetailCtx({ reservation: res, property: prop })}
            />
          )}
        </main>
      </div>

      {/* Desktop Split-View Right Drawer */}
      {detailCtx && (
        <ReservationDetailSheet
          key={`dock-${detailCtx.reservation.id}`}
          variant="docked"
          open={Boolean(detailCtx)}
          reservation={detailCtx.reservation}
          property={detailCtx.property}
          onClose={() => setDetailCtx(null)}
          onChanged={async (msg) => {
            if (msg) showToast(msg);
            await refreshAll();
          }}
          onStartMove={handleStartMove}
        />
      )}

      {/* Mobile Bottom Sheet Detail Drawer */}
      {detailCtx && (
        <div className="lg:hidden">
          <ReservationDetailSheet
            key={`sheet-${detailCtx.reservation.id}`}
            variant="sheet"
            open={Boolean(detailCtx)}
            reservation={detailCtx.reservation}
            property={detailCtx.property}
            onClose={() => setDetailCtx(null)}
            onChanged={async (msg) => {
              if (msg) showToast(msg);
              await refreshAll();
            }}
            onStartMove={handleStartMove}
          />
        </div>
      )}

      {/* Toast */}
      {toast && !undoState && (
        <div
          role="status"
          className="fixed bottom-4 left-1/2 -translate-x-1/2 z-40 rounded-md bg-[#1c1917] text-white px-4 py-2.5 text-xs font-semibold max-w-[92vw] text-center"
        >
          {toast}
        </div>
      )}

      {/* 10-second Undo Bar after Move */}
      {undoState && (
        <div className="fixed bottom-4 left-3 right-3 sm:left-1/2 sm:right-auto sm:-translate-x-1/2 sm:min-w-[380px] z-40 flex items-center justify-between gap-3 rounded-md bg-[#1c1917] text-white px-3.5 py-2.5">
          <div className="text-xs leading-snug min-w-0 truncate">
            <strong>{shortGuestName(undoState.guestName)}</strong>: {undoState.previousPropertyName} →{" "}
            <strong>{undoState.targetPropertyName}</strong>
          </div>
          <button
            type="button"
            disabled={moveBusy}
            onClick={handleUndoMove}
            className="min-h-[40px] px-3 flex items-center gap-1.5 rounded-sm bg-[#fef08a] text-[#713f12] text-xs font-bold shrink-0"
          >
            <Undo2 size={14} />
            <span>Geri al</span>
          </button>
        </div>
      )}

      {/* Move Confirmation Dialog */}
      <BottomSheet
        open={Boolean(moveContext && moveConfirmTarget)}
        title="Taşımayı Onayla"
        onClose={() => setMoveConfirmTarget(null)}
      >
        {moveContext && moveConfirmTarget && (
          <div className="space-y-4">
            <p className="text-sm font-semibold text-[#1c1917]">
              {shortGuestName(moveContext.reservation.guestName)},{" "}
              {formatDateRangeTr(moveContext.reservation.checkIn, moveContext.reservation.checkOut)}:{" "}
              {moveContext.options.currentPropertyName} → {moveConfirmTarget.name}
            </p>
            <p className="text-xs text-[#57534e]">
              Tarihler, toplam tutar, ödemeler ve misafir paylaşım linki değişmez.
            </p>

            {(moveConfirmTarget.lowerCapacity || moveConfirmTarget.differentOwner) && (
              <div className="space-y-2">
                {moveConfirmTarget.lowerCapacity && (
                  <div className="flex items-start gap-2 rounded-md border border-amber-400 bg-amber-50 px-3 py-2 text-xs text-amber-950">
                    <AlertTriangle size={15} className="shrink-0 mt-0.5" />
                    <span>
                      Hedef bungalovun kapasitesi daha düşük ({moveConfirmTarget.maxGuests} kişi; mevcut{" "}
                      {moveContext.options.currentMaxGuests} kişi).
                    </span>
                  </div>
                )}
                {moveConfirmTarget.differentOwner && (
                  <div className="flex items-start gap-2 rounded-md border border-amber-400 bg-amber-50 px-3 py-2 text-xs text-amber-950">
                    <AlertTriangle size={15} className="shrink-0 mt-0.5" />
                    <span>Mülk sahipleri farklı: bu konaklamanın geliri yeni villanın sahibine geçer.</span>
                  </div>
                )}
              </div>
            )}

            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                onClick={() => setMoveConfirmTarget(null)}
                className="min-h-[46px] rounded-md border border-[#d6d3d1] bg-white text-sm font-semibold"
              >
                Vazgeç
              </button>
              <button
                type="button"
                disabled={moveBusy}
                onClick={confirmMove}
                className="min-h-[46px] rounded-md bg-[#14532d] hover:bg-[#166534] disabled:opacity-60 text-white text-sm font-semibold"
              >
                {moveBusy ? "Taşınıyor..." : "Taşımayı Onayla"}
              </button>
            </div>
          </div>
        )}
      </BottomSheet>

      {/* Quick Vacancy Finder */}
      <AvailableFinderSheet
        open={finderOpen}
        businessId={selectedBusinessId}
        onClose={() => setFinderOpen(false)}
        onPickProperty={handleFinderPick}
      />

      {/* Create Reservation Sheet */}
      {createCtx && (
        <CreateReservationSheet
          key={createCtx.key}
          open={Boolean(createCtx)}
          properties={rawProperties}
          property={createCtx.property}
          initialCheckIn={createCtx.checkIn}
          initialCheckOut={createCtx.checkOut}
          onClose={() => setCreateCtx(null)}
          onCreated={async () => {
            setCreateCtx(null);
            showToast("Rezervasyon oluşturuldu.");
            await refreshAll();
          }}
        />
      )}

      {/* Businesses & Villas Management */}
      <ManageEntitiesSheet
        open={manageOpen}
        businesses={businesses}
        properties={rawProperties}
        onClose={() => setManageOpen(false)}
        onSaved={async (msg) => {
          showToast(msg);
          await refreshAll();
        }}
      />
    </div>
  );
}
