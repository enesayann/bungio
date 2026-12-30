"use client";

import { AlertTriangle, Undo2 } from "lucide-react";
import { formatDateRangeTr } from "@/lib/dates";
import { shortGuestName } from "@/lib/format";
import { useIsDesktop } from "@/hooks/useIsDesktop";
import { useOperatorCalendar } from "@/hooks/useOperatorCalendar";
import { DesktopWorkspace } from "@/components/desktop/DesktopWorkspace";
import { MobileWorkspace } from "@/components/mobile/MobileWorkspace";
import { AvailableFinderSheet } from "@/components/AvailableFinderSheet";
import { CreateReservationSheet } from "@/components/CreateReservationSheet";
import { ManageEntitiesSheet } from "@/components/ManageEntitiesSheet";
import { BottomSheet } from "@/components/BottomSheet";

export function OperatorWorkspace() {
  const isDesktop = useIsDesktop();
  const workspace = useOperatorCalendar();

  const {
    businesses,
    selectedBusinessId,
    toast,
    showToast,
    finderOpen,
    setFinderOpen,
    manageOpen,
    setManageOpen,
    createCtx,
    setCreateCtx,
    moveContext,
    moveConfirmTarget,
    setMoveConfirmTarget,
    moveBusy,
    undoState,
    rawProperties,
    refreshAll,
    handleLogout,
    confirmMove,
    handleUndoMove,
    handleFinderPick,
  } = workspace;

  return (
    <>
      <div className="hidden lg:flex min-h-dvh w-full">
        <DesktopWorkspace workspace={workspace} showDockedDetail={isDesktop} />
      </div>

      <div className="lg:hidden min-h-dvh w-full">
        <MobileWorkspace workspace={workspace} showSheetDetail={!isDesktop} />
      </div>

      {/* Toast */}
      {toast && !undoState && (
        <div
          role="status"
          className="fixed bottom-[68px] lg:bottom-4 left-1/2 -translate-x-1/2 z-40 rounded-md bg-[#1c1917] text-white px-4 py-2.5 text-xs font-semibold max-w-[92vw] text-center"
        >
          {toast}
        </div>
      )}

      {/* 10-second Undo Bar after Move */}
      {undoState && (
        <div className="fixed bottom-[68px] lg:bottom-4 left-3 right-3 sm:left-1/2 sm:right-auto sm:-translate-x-1/2 sm:min-w-[380px] z-40 flex items-center justify-between gap-3 rounded-md bg-[#1c1917] text-white px-3.5 py-2.5">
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
        onLogout={handleLogout}
      />
    </>
  );
}
