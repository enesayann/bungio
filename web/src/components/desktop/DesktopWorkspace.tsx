"use client";

import { addDays, addMonths } from "@/lib/dates";
import type { useOperatorCalendar } from "@/hooks/useOperatorCalendar";
import { DesktopSidebar } from "@/components/desktop/DesktopSidebar";
import { DesktopTopStrip } from "@/components/desktop/DesktopTopStrip";
import { DesktopFilterBar } from "@/components/desktop/DesktopFilterBar";
import { DesktopTimelineCalendar } from "@/components/desktop/DesktopTimelineCalendar";
import { MonthlyCalendar } from "@/components/MonthlyCalendar";
import { ReservationDetailSheet } from "@/components/ReservationDetailSheet";

interface DesktopWorkspaceProps {
  workspace: ReturnType<typeof useOperatorCalendar>;
  showDockedDetail: boolean;
}

export function DesktopWorkspace({ workspace, showDockedDetail }: DesktopWorkspaceProps) {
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
    calendar,
    loading,
    error,
    detailCtx,
    setDetailCtx,
    setCreateCtx,
    setFinderOpen,
    setManageOpen,
    moveContext,
    setMoveContext,
    setMoveConfirmTarget,
    rawProperties,
    rawReservations,
    visibleProperties,
    visibleReservations,
    showToast,
    refreshAll,
    handleLogout,
    handleStartMove,
    openNewReservationFromToolbar,
  } = workspace;

  return (
    <div className="min-h-dvh w-full bg-[#fafaf9] flex">
      <DesktopSidebar
        onOpenManage={() => setManageOpen(true)}
        onOpenFinder={() => setFinderOpen(true)}
        onLogout={handleLogout}
      />

      <div className="flex-1 min-w-0 flex flex-col pb-6">
        <DesktopTopStrip
          businesses={businesses}
          selectedBusinessId={selectedBusinessId}
          viewMode={viewMode}
          onSelectBusiness={(id) => {
            setSelectedBusinessId(id);
            setMoveContext(null);
          }}
          onChangeView={(mode) => {
            setViewMode(mode);
            if (mode === "monthly") setMoveContext(null);
          }}
        />

        <main className="px-4 py-3 space-y-2.5 flex-1">
          {error && (
            <div
              role="alert"
              className="rounded-md border border-red-300 bg-red-50 px-3 py-2.5 text-sm text-red-800"
            >
              {error}
            </div>
          )}

          {viewMode === "timeline" && !moveContext && (
            <DesktopFilterBar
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
            <DesktopTimelineCalendar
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

      {showDockedDetail && detailCtx && (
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
    </div>
  );
}
