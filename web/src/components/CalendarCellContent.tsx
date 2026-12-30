"use client";

import type { Reservation } from "@/lib/types";
import { shortGuestName, statusMarkerTr } from "@/lib/format";

export interface DayOccupancy {
  departing: Reservation | null;
  staying: Reservation | null;
}

export function getDayOccupancy(reservations: Reservation[], day: string): DayOccupancy {
  let departing: Reservation | null = null;
  let staying: Reservation | null = null;
  for (const r of reservations) {
    if (r.status === "CANCELLED" || r.status === "EXPIRED") continue;
    if (r.checkOut === day) {
      departing = r;
    }
    if (r.checkIn <= day && day < r.checkOut) {
      staying = r;
    }
  }
  return { departing, staying };
}

function colorsFor(res: Reservation | null): { bg: string; text: string } {
  if (!res) {
    return { bg: "bg-white", text: "text-[#57534e]" };
  }
  if (res.status === "HOLD") {
    return { bg: "bg-[#fef08a]", text: "text-[#713f12]" };
  }
  if (res.status === "PAID_IN_FULL") {
    return { bg: "bg-[#14532d]", text: "text-white" };
  }
  return { bg: "bg-[#dc2626]", text: "text-white" };
}

interface DayCellLayersProps {
  occupancy: DayOccupancy;
  compact?: boolean;
  labelPrefix?: React.ReactNode;
}

/**
 * Renders crisp solid or half-split (checkout day) cell fill without CSS gradients.
 * Always pairs color with short guest name and status marker (Ops / Kısmi / Tam).
 */
export function DayCellLayers({ occupancy, compact = false, labelPrefix }: DayCellLayersProps) {
  const { departing, staying } = occupancy;
  const isCheckout = Boolean(departing);
  const active = staying || departing;

  const stayStyle = colorsFor(staying);
  const depStyle = colorsFor(departing);

  return (
    <div className="relative w-full h-full overflow-hidden">
      {isCheckout ? (
        <div className="absolute inset-0 flex">
          <div className={`w-1/2 h-full ${depStyle.bg}`} />
          <div className={`w-1/2 h-full ${stayStyle.bg}`} />
        </div>
      ) : (
        <div className={`absolute inset-0 ${stayStyle.bg}`} />
      )}

      <div
        className={`relative w-full h-full flex flex-col justify-between p-1 ${
          staying ? stayStyle.text : isCheckout ? "text-[#1c1917]" : "text-[#57534e]"
        }`}
      >
        <div className="flex items-start justify-between gap-0.5 leading-none">
          {labelPrefix}
          {staying && (
            <span
              className={`text-[9px] font-bold uppercase tracking-tight px-1 py-0.5 rounded-sm ${
                staying.status === "HOLD"
                  ? "bg-[#ca8a04]/25 text-[#713f12]"
                  : "bg-black/20 text-white"
              }`}
            >
              {statusMarkerTr(staying.status)}
            </span>
          )}
        </div>

        {active && (
          <span
            className={`${
              compact ? "text-[10px]" : "text-[11px]"
            } font-semibold leading-tight truncate block ${
              isCheckout && !staying
                ? "text-[#1c1917] bg-white/90 px-0.5 rounded-sm self-start"
                : ""
            }`}
          >
            {isCheckout && !staying ? `Çık: ${shortGuestName(departing!.guestName)}` : shortGuestName(active.guestName)}
          </span>
        )}
      </div>
    </div>
  );
}
