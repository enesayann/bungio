"use client";

import { useState } from "react";
import { addDays, addMonths } from "@/lib/dates";
import { EMPTY_FILTERS } from "@/lib/filters";
import type { useOperatorCalendar } from "@/hooks/useOperatorCalendar";
import { MobileTopBar } from "@/components/mobile/MobileTopBar";
import { MobileFilterSheet } from "@/components/mobile/MobileFilterSheet";
import { MobileTimelineCalendar } from "@/components/mobile/MobileTimelineCalendar";
import { MobileBottomNav } from "@/components/mobile/MobileBottomNav";
import { MonthlyCalendar } from "@/components/MonthlyCalendar";
import { ReservationDetailSheet } from "@/components/ReservationDetailSheet";

interface MobileWorkspaceProps {
  workspace: ReturnType<typeof useOperatorCalendar>;
  showSheetDetail: boolean;
}

export function MobileWorkspace({ workspace, showSheetDetail }: MobileWorkspaceProps) {
  const [filterSheetOpen, setFilterSheetOpen] = useState(false);

  const {
    businesses,
    selectedBusinessId,
    setSelectedBusinessId,
    viewMode,
    setViewMode,
    timelineFrom,
    setTimelineFrom,
    dayCount,
    setDayCount,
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
    finderOpen,
    setFinderOpen,
    manageOpen,
    setManageOpen,
    detailCtx,
    setDetailCtx,
    setCreateCtx,
    moveContext,
    setMoveContext,
    setMoveConfirmTarget,
    rawProperties,
    rawReservations,
    visibleProperties,
    visibleReservations,
    showToast,
    refreshAll,
    handleStartMove,
    openNewReservationFromToolbar,
  } = workspace;

  const calendarActive = !finderOpen && !manageOpen && !filterSheetOpen;

  return (
    <div className="min-h-dvh w-full bg-[#fafaf9] flex flex-col">
      <MobileTopBar
        businesses={businesses}
        selectedBusinessId={selectedBusinessId}
        viewMode={viewMode}
        fromDate={timelineFrom}
        dayCount={dayCount}
        activeFilterCount={activeFilterCount}
        onSelectBusiness={(id) => {
          setSelectedBusinessId(id);
          setMoveContext(null);
        }}
        onChangeView={(mode) => {
          setViewMode(mode);
          if (mode === "monthly") setMoveContext(null);
        }}
        onOpenFilters={() => setFilterSheetOpen(true)}
        onShiftWindow={(delta) => setTimelineFrom((prev) => addDays(prev, delta))}
        onJumpDate={(ymd) => setTimelineFrom(ymd)}
      />

      <main className="px-2 py-2 pb-[74px] space-y-2 flex-1">
        {error && (
          <div
            role="alert"
            className="rounded-md border border-red-300 bg-red-50 px-3 py-2 text-xs text-red-800"
          >
            {error}
          </div>
        )}

        {loading && !calendar ? (
          <div className="bg-white border border-[#e7e5e4] rounded-lg py-10 text-center text-xs text-[#57534e]">
            Takvim yükleniyor...
          </div>
        ) : viewMode === "timeline" ? (
          <MobileTimelineCalendar
            fromDate={timelineFrom}
            dayCount={dayCount}
            properties={visibleProperties}
            totalProperties={rawProperties.length}
            activeFilterCount={activeFilterCount}
            reservations={visibleReservations}
            selectedReservationId={detailCtx?.reservation.id ?? null}
            moveContext={moveContext}
            onClearFilters={() => setFilters(EMPTY_FILTERS)}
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

      <MobileBottomNav
        calendarActive={calendarActive}
        finderOpen={finderOpen}
        manageOpen={manageOpen}
        onTapCalendar={() => {
          setFinderOpen(false);
          setManageOpen(false);
          setFilterSheetOpen(false);
        }}
        onTapFinder={() => setFinderOpen(true)}
        onTapManage={() => setManageOpen(true)}
        onTapAdd={openNewReservationFromToolbar}
      />

      <MobileFilterSheet
        open={filterSheetOpen}
        filters={filters}
        dayCount={dayCount}
        totalProperties={rawProperties.length}
        visibleProperties={visibleProperties.length}
        onChangeFilters={setFilters}
        onChangeDayCount={setDayCount}
        onClose={() => setFilterSheetOpen(false)}
      />

      {showSheetDetail && detailCtx && (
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
      )}
    </div>
  );
}
