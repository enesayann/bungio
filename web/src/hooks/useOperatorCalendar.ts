"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { useRouter } from "next/navigation";
import { ApiClientError, apiRequest, generateIdempotencyKey } from "@/lib/api";
import {
  addDays,
  monthEndExclusiveYmd,
  monthStartYmd,
  parseYmd,
  todayIstanbul,
} from "@/lib/dates";
import { EMPTY_FILTERS, countActiveFilters, type CalendarFilters } from "@/lib/filters";
import type {
  AvailablePropertyOption,
  Business,
  CalendarResponse,
  MoveOptionsResponse,
  MoveTargetOption,
  Property,
  Reservation,
} from "@/lib/types";

export interface CreateReservationCtx {
  property: Property | null;
  checkIn: string;
  checkOut?: string;
  key: number;
}

export interface DetailCtx {
  reservation: Reservation;
  property: Property | null;
}

export interface MoveContext {
  reservation: Reservation;
  options: MoveOptionsResponse;
}

export interface UndoState {
  reservationId: string;
  guestName: string;
  previousPropertyId: string;
  previousPropertyName: string;
  targetPropertyName: string;
}

export function useOperatorCalendar() {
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
  const [createCtx, setCreateCtx] = useState<CreateReservationCtx | null>(null);
  const [detailCtx, setDetailCtx] = useState<DetailCtx | null>(null);

  // Move flow
  const [moveContext, setMoveContext] = useState<MoveContext | null>(null);
  const [moveConfirmTarget, setMoveConfirmTarget] = useState<MoveTargetOption | null>(null);
  const [moveBusy, setMoveBusy] = useState(false);
  const [undoState, setUndoState] = useState<UndoState | null>(null);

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
  const activeFilterCount = useMemo(() => countActiveFilters(filters), [filters]);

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

  const handleLogout = useCallback(async () => {
    await apiRequest("/api/auth/logout", { method: "POST" }).catch(() => {});
    router.replace("/login");
    router.refresh();
  }, [router]);

  const handleStartMove = useCallback(
    async (reservation: Reservation) => {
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
    },
    [dayCount, showToast, timelineFrom]
  );

  const confirmMove = useCallback(async () => {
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
  }, [moveBusy, moveConfirmTarget, moveContext, refreshAll]);

  const handleUndoMove = useCallback(async () => {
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
  }, [moveBusy, refreshAll, showToast, undoState]);

  const handleFinderPick = useCallback(
    (option: AvailablePropertyOption, checkIn: string, checkOut: string) => {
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
    },
    [rawProperties]
  );

  const openNewReservationFromToolbar = useCallback(() => {
    const defaultProp = visibleProperties[0] ?? rawProperties[0] ?? null;
    if (!defaultProp) {
      showToast("Önce bir bungalov veya villa ekleyin.");
      return;
    }
    const today = todayIstanbul();
    setCreateCtx({
      property: defaultProp,
      checkIn: today,
      checkOut: addDays(today, 2),
      key: Date.now(),
    });
  }, [rawProperties, showToast, visibleProperties]);

  return {
    businesses,
    selectedBusinessId,
    setSelectedBusinessId,
    viewMode,
    setViewMode,
    timelineFrom,
    setTimelineFrom,
    dayCount,
    setDayCount,
    density,
    setDensity,
    monthYear,
    setMonthYear,
    monthNum,
    setMonthNum,
    monthlyPropertyId,
    setMonthlyPropertyId,
    filters,
    setFilters,
    activeFilterCount,
    calendar,
    loading,
    error,
    setError,
    toast,
    showToast,
    finderOpen,
    setFinderOpen,
    manageOpen,
    setManageOpen,
    createCtx,
    setCreateCtx,
    detailCtx,
    setDetailCtx,
    moveContext,
    setMoveContext,
    moveConfirmTarget,
    setMoveConfirmTarget,
    moveBusy,
    undoState,
    rawProperties,
    rawReservations,
    visibleProperties,
    visibleReservations,
    refreshAll,
    handleLogout,
    handleStartMove,
    confirmMove,
    handleUndoMove,
    handleFinderPick,
    openNewReservationFromToolbar,
  };
}
