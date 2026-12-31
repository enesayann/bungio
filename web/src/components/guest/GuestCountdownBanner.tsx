"use client";

import { useEffect, useState } from "react";
import { CheckCircle2, Clock, XCircle } from "lucide-react";
import type { ReservationStatus } from "@/lib/types";

interface GuestCountdownBannerProps {
  status: ReservationStatus;
  holdExpiresAt: string | null;
  serverNowMs: number;
  onExpired?: () => void;
}

function formatRemaining(msLeft: number): string {
  const totalSec = Math.max(0, Math.floor(msLeft / 1000));
  const hrs = Math.floor(totalSec / 3600);
  const mins = Math.floor((totalSec % 3600) / 60);
  const secs = totalSec % 60;
  if (hrs > 0) {
    return `${hrs} sa ${String(mins).padStart(2, "0")} dk ${String(secs).padStart(2, "0")} sn`;
  }
  return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`;
}

export function GuestCountdownBanner({
  status,
  holdExpiresAt,
  serverNowMs,
  onExpired,
}: GuestCountdownBannerProps) {
  const [nowMs, setNowMs] = useState(serverNowMs);

  useEffect(() => {
    if (status !== "HOLD" || !holdExpiresAt) return;
    const id = setInterval(() => {
      const next = Date.now();
      setNowMs(next);
      if (new Date(holdExpiresAt).getTime() <= next && onExpired) {
        onExpired();
      }
    }, 1000);
    return () => clearInterval(id);
  }, [holdExpiresAt, onExpired, status]);

  if (status === "PAID_IN_FULL") {
    return (
      <div className="rounded-xl bg-[#DCFCE7] border border-[#86EFAC] p-4 flex items-start gap-3 text-[#14532D]">
        <CheckCircle2 size={20} className="shrink-0 mt-0.5" />
        <div>
          <div className="text-sm font-bold">Ödemeniz tamamlandı</div>
          <p className="text-xs mt-0.5 leading-relaxed">
            Rezervasyonunuz kesinleşti. İyi tatiller dileriz.
          </p>
        </div>
      </div>
    );
  }

  if (status === "CONFIRMED") {
    return (
      <div className="rounded-xl bg-[#DBEAFE] border border-[#93C5FD] p-4 flex items-start gap-3 text-[#1E40AF]">
        <CheckCircle2 size={20} className="shrink-0 mt-0.5" />
        <div>
          <div className="text-sm font-bold">Rezervasyonunuz onaylandı</div>
          <p className="text-xs mt-0.5 leading-relaxed">
            Kaporanız alındı. Kalan tutarı girişte veya tesisle anlaştığınız şekilde ödeyebilirsiniz.
          </p>
        </div>
      </div>
    );
  }

  if (status === "CANCELLED") {
    return (
      <div className="rounded-xl bg-[#FEF2F2] border border-[#FECACA] p-4 flex items-start gap-3 text-[#B91C1C]">
        <XCircle size={20} className="shrink-0 mt-0.5" />
        <div>
          <div className="text-sm font-bold">Rezervasyon iptal edildi</div>
          <p className="text-xs mt-0.5 leading-relaxed">
            Sorularınız için işletmeyle WhatsApp üzerinden iletişime geçebilirsiniz.
          </p>
        </div>
      </div>
    );
  }

  const msLeft = holdExpiresAt ? new Date(holdExpiresAt).getTime() - nowMs : 0;
  const isExpired = status === "EXPIRED" || (holdExpiresAt !== null && msLeft <= 0);

  if (isExpired) {
    return (
      <div className="rounded-xl bg-[#F5F5F4] border border-[#D6D3D1] p-4 flex items-start gap-3 text-[#57534E]">
        <Clock size={20} className="shrink-0 mt-0.5" />
        <div>
          <div className="text-sm font-bold text-[#1C1917]">Ön rezervasyon süresi doldu</div>
          <p className="text-xs mt-0.5 leading-relaxed">
            Güvenliğiniz için ödeme (IBAN) bilgileri gizlendi. Yeni müsaitlik için işletmeyle iletişime geçin.
          </p>
        </div>
      </div>
    );
  }

  return (
    <div className="rounded-xl bg-[#FEF3C7] border border-[#F59E0B] p-4 flex items-center justify-between gap-3 text-[#92400E]">
      <div className="flex items-start gap-2.5 min-w-0">
        <Clock size={20} className="shrink-0 mt-0.5" />
        <div>
          <div className="text-sm font-bold">Ön rezervasyonunuz tutuluyor</div>
          <p className="text-xs mt-0.5 leading-relaxed">
            Tarihlerinizin kapanmaması için süre içinde kaporanızı iletin.
          </p>
        </div>
      </div>
      <div className="shrink-0 rounded-lg bg-white border border-[#F59E0B]/60 px-3 py-1.5 text-center">
        <div className="text-[10px] font-semibold uppercase tracking-wide">Kalan</div>
        <div className="text-sm font-bold tabular-nums">{formatRemaining(msLeft)}</div>
      </div>
    </div>
  );
}
