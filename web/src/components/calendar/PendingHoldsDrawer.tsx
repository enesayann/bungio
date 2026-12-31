"use client";

import { Clock, MessageCircle } from "lucide-react";
import { AppDrawer } from "@/components/ui/drawer";
import { Button } from "@/components/ui/button";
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
}

export function PendingHoldsDrawer({
  open,
  onOpenChange,
  holds,
  properties,
  onOpenPayment,
}: PendingHoldsDrawerProps) {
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
                  <div className="inline-flex items-center gap-1.5 text-xs font-semibold text-[#92400E] tabular-nums">
                    <Clock size={13} />
                    <span>{deadlineTime}&apos;ye kadar tutuluyor</span>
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
