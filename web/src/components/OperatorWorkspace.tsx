"use client";

import { useCallback, useEffect, useState } from "react";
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
import { TimelineCalendar } from "@/components/TimelineCalendar";
import { MonthlyCalendar } from "@/components/MonthlyCalendar";
import { AvailableFinderSheet } from "@/components/AvailableFinderSheet";
import { CreateReservationSheet } from "@/components/CreateReservationSheet";
import { ReservationDetailSheet } from "@/components/ReservationDetailSheet";
import { ManageEntitiesSheet } from "@/components/ManageEntitiesSheet";
import { BottomSheet } from "@/components/BottomSheet";

const TIMELINE_DAYS = 14;

export function OperatorWorkspace() {
  const router = useRouter();
  const initialToday = todayIstanbul();
  const initialParsed = parseYmd(initialToday);

  const [businesses, setBusinesses] = useState<Business[]>([]);
  const [selectedBusinessId, setSelectedBusinessId] = useState("");
  const [viewMode, setViewMode] = useState<"timeline" | "monthly">("timeline");

  const [timelineFrom, setTimelineFrom] = useState(initialToday);
  const [monthYear, setMonthYear] = useState(initialParsed.year);
  const [monthNum, setMonthNum] = useState(initialParsed.month);
  const [monthlyPropertyId, setMonthlyPropertyId] = useState("");

  const [calendar, setCalendar] = useState<CalendarResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  // Sheets
  const [finderOpen, setFinderOpen] = useState(false);
  const [manageOpen, setManageOpen] = useState(false);
  const [createCtx, setCreateCtx] = useState<{
    property: Property;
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
    async (bizId: string, mode: "timeline" | "monthly", tFrom: string, y: number, m: number) => {
      const from = mode === "timeline" ? tFrom : monthStartYmd(y, m);
      const to = mode === "timeline" ? addDays(tFrom, TIMELINE_DAYS) : monthEndExclusiveYmd(y, m);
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
          loadCalendar(bizId, viewMode, timelineFrom, monthYear, monthNum),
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
    [loadBusinesses, loadCalendar, monthNum, monthYear, router, selectedBusinessId, timelineFrom, viewMode]
  );

  useEffect(() => {
    let active = true;
    const from = viewMode === "timeline" ? timelineFrom : monthStartYmd(monthYear, monthNum);
    const to =
      viewMode === "timeline"
        ? addDays(timelineFrom, TIMELINE_DAYS)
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
  }, [monthNum, monthYear, router, selectedBusinessId, timelineFrom, viewMode]);

  // Auto-hide 10-second Undo bar
  useEffect(() => {
    if (!undoState) return;
    const t = setTimeout(() => setUndoState(null), 10_000);
    return () => clearTimeout(t);
  }, [undoState]);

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
      // Make sure the reservation's dates are visible in the timeline window
      if (reservation.checkIn < timelineFrom || reservation.checkOut > addDays(timelineFrom, TIMELINE_DAYS)) {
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
      calendar?.properties.find((p) => p.id === option.id) ?? {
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

  const properties = calendar?.properties ?? [];
  const reservations = calendar?.reservations ?? [];

  return (
    <div className="min-h-dvh bg-[#fafaf9] pb-20">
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

      <main className="max-w-7xl mx-auto px-3 py-3 space-y-3">
        {error && (
          <div
            role="alert"
            className="rounded-md border border-red-300 bg-red-50 px-3 py-2.5 text-sm text-red-800"
          >
            {error}
          </div>
        )}

        {loading && !calendar ? (
          <div className="bg-white border border-[#e7e5e4] rounded-lg py-12 text-center text-sm text-[#57534e]">
            Takvim yükleniyor...
          </div>
        ) : viewMode === "timeline" ? (
          <TimelineCalendar
            fromDate={timelineFrom}
            dayCount={TIMELINE_DAYS}
            properties={properties}
            reservations={reservations}
            moveContext={moveContext}
            onShiftWindow={(delta) => setTimelineFrom((prev) => addDays(prev, delta))}
            onJumpToday={() => setTimelineFrom(todayIstanbul())}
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
            properties={properties}
            selectedPropertyId={monthlyPropertyId}
            reservations={reservations}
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
        <div className="fixed bottom-4 left-3 right-3 sm:left-1/2 sm:right-auto sm:-translate-x-1/2 sm:min-w-[360px] z-40 flex items-center justify-between gap-3 rounded-md bg-[#1c1917] text-white px-3.5 py-2.5">
          <div className="text-xs leading-snug min-w-0 truncate">
            <strong>{shortGuestName(undoState.guestName)}</strong> → {undoState.targetPropertyName}
          </div>
          <button
            type="button"
            disabled={moveBusy}
            onClick={handleUndoMove}
            className="min-h-[44px] px-3 flex items-center gap-1.5 rounded-sm bg-[#fef08a] text-[#713f12] text-xs font-bold shrink-0"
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

      {/* Reservation Detail Sheet */}
      {detailCtx && (
        <ReservationDetailSheet
          key={detailCtx.reservation.id}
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

      {/* Businesses & Villas Management */}
      <ManageEntitiesSheet
        open={manageOpen}
        businesses={businesses}
        properties={properties}
        onClose={() => setManageOpen(false)}
        onSaved={async (msg) => {
          showToast(msg);
          await refreshAll();
        }}
      />
    </div>
  );
}
