"use client";

import { useState } from "react";
import { Clock, MessageCircle } from "lucide-react";
import { AppDrawer } from "@/components/ui/drawer";
import { Button } from "@/components/ui/button";
import { ApiClientError, apiRequest } from "@/lib/api";
import { formatIstanbulTime, formatTrRange } from "@/lib/dates";
import { formatTry } from "@/lib/format";
import { buildHoldReminderMessage, buildWaMeHref } from "@/lib/whatsapp";
import type { Property, Reservation } from "@/lib/types";

interface PendingHoldsDrawerProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  holds: Reservation[];
  properties: Property[];
  onOpenPayment: (reservation: Reservation, property: Property | null) => void;
  onChanged?: () => Promise<void>;
}

export function PendingHoldsDrawer({
  open,
  onOpenChange,
  holds,
  properties,
  onOpenPayment,
  onChanged,
}: PendingHoldsDrawerProps) {
  const [extendingId, setExtendingId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function handleExtend(resId: string) {
    if (extendingId) return;
    setExtendingId(resId);
    setError(null);
    try {
      await apiRequest(`/api/proxy/reservations/${resId}/extend-hold`, {
        method: "POST",
        body: { extendMinutes: 120 },
      });
      if (onChanged) {
        await onChanged();
      }
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Süre uzatılamadı.");
    } finally {
      setExtendingId(null);
    }
  }

  return (
    <AppDrawer
      open={open}
      onOpenChange={onOpenChange}
      title="Kapora Bekleyenler"
      subtitle={
        holds.length > 0
          ? "Süresi en az kalan en üstte listeleniyor"
          : "Şu an bekleyen ön rezervasyon yok"
      }
    >
      {error && (
        <div
          role="alert"
          className="mb-3 rounded-lg border border-red-300 bg-red-50 px-3 py-2 text-xs text-red-800"
        >
          {error}
        </div>
      )}

      {holds.length === 0 ? (
        <div className="py-10 text-center text-sm text-[#57534E]">
          Tüm tarihler temiz — kapora bekleyen kayıt yok.
        </div>
      ) : (
        <ul className="space-y-2.5">
          {holds.map((res) => {
            const prop = properties.find((p) => p.id === res.propertyId) ?? null;
            const deadlineTime = formatIstanbulTime(res.holdExpiresAt);
            const reminderHref = buildWaMeHref(
              res.guestPhone,
              buildHoldReminderMessage({
                guestName: res.guestName,
                propertyName: prop?.name ?? "Seçili Villa",
                checkIn: res.checkIn,
                checkOut: res.checkOut,
                holdDeadlineTime: deadlineTime || null,
              })
            );
            const isExtending = extendingId === res.id;

            return (
              <li
                key={res.id}
                className="rounded-xl border border-[#F59E0B]/70 bg-[#FEF3C7]/35 p-3.5 space-y-3"
              >
                <div className="flex items-start justify-between gap-2">
                  <div className="min-w-0">
                    <div className="text-sm font-bold text-[#1C1917] truncate">{res.guestName}</div>
                    <div className="text-xs text-[#57534E] tabular-nums mt-0.5">
                      {prop?.name ?? "—"} · {formatTrRange(res.checkIn, res.checkOut)}
                    </div>
                  </div>
                  <div className="text-right shrink-0 tabular-nums">
                    <div className="text-sm font-bold text-[#1C1917]">
                      {formatTry(res.totalAmountTry)}
                    </div>
                  </div>
                </div>

                {deadlineTime && (
                  <div className="flex items-center justify-between gap-2">
                    <div className="inline-flex items-center gap-1.5 text-xs font-semibold text-[#92400E] tabular-nums">
                      <Clock size={13} />
                      <span>{deadlineTime}&apos;ye kadar tutuluyor</span>
                    </div>
                    <button
                      type="button"
                      disabled={Boolean(extendingId)}
                      onClick={() => void handleExtend(res.id)}
                      className="min-h-[32px] px-2.5 rounded-lg border border-[#F59E0B] bg-white hover:bg-[#FEF3C7] text-[11px] font-bold text-[#92400E] disabled:opacity-50 cursor-pointer"
                    >
                      {isExtending ? "Uzatılıyor..." : "+2 Saat Uzat"}
                    </button>
                  </div>
                )}

                <div className="grid grid-cols-2 gap-2">
                  <a
                    href={reminderHref}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="min-h-[42px] rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] text-xs font-bold text-[#1C1917] flex items-center justify-center gap-1.5"
                  >
                    <MessageCircle size={15} className="text-[#92400E]" />
                    <span>Hatırlat (WA)</span>
                  </a>
                  <Button
                    size="sm"
                    className="min-h-[42px] text-xs font-bold"
                    onClick={() => onOpenPayment(res, prop)}
                  >
                    Kapora Al
                  </Button>
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </AppDrawer>
  );
}
