"use client";

import { useState } from "react";
import { CalendarDays, MapPin, MessageCircle } from "lucide-react";
import { formatTrRange } from "@/lib/dates";
import { formatTry } from "@/lib/format";
import { formatReservationCode } from "@/lib/status";
import { buildGuestReceiptMessage, buildWaMeHref } from "@/lib/whatsapp";
import { GuestCountdownBanner } from "@/components/guest/GuestCountdownBanner";
import { GuestIbanCard } from "@/components/guest/GuestIbanCard";
import { GuestPolicyCard } from "@/components/guest/GuestPolicyCard";
import type { PublicReservationView } from "@/lib/types";

interface GuestReservationViewProps {
  initialData: PublicReservationView;
  serverNowMs: number;
}

export function GuestReservationView({ initialData, serverNowMs }: GuestReservationViewProps) {
  const data = initialData;
  const initiallyExpired =
    data.status === "HOLD" &&
    Boolean(data.holdExpiresAt) &&
    new Date(data.holdExpiresAt!).getTime() <= serverNowMs;
  const [expiredLocally, setExpiredLocally] = useState(initiallyExpired);
  const effectiveStatus = expiredLocally && data.status === "HOLD" ? "EXPIRED" : data.status;
  const hideIban = effectiveStatus === "EXPIRED" || effectiveStatus === "CANCELLED" || !data.ibanInfo;

  const waHref = buildWaMeHref(
    data.businessWhatsappPhone,
    buildGuestReceiptMessage({
      businessName: data.businessName,
      propertyName: data.propertyName,
      publicToken: data.publicToken,
      checkIn: data.checkIn,
      checkOut: data.checkOut,
    })
  );

  return (
    <div className="min-h-dvh bg-[#FAFAF9] pb-[88px] lg:pb-12">
      <header className="bg-white border-b border-[#E7E5E4] px-4 py-3">
        <div className="max-w-4xl mx-auto flex items-center justify-between gap-2">
          <div>
            <div className="text-base font-extrabold tracking-tight text-[#14532D]">
              {data.businessName}
            </div>
            <div className="text-[11px] text-[#57534E]">Rezervasyon Özeti</div>
          </div>
          <span className="font-mono text-xs font-semibold text-[#57534E] bg-[#F5F5F4] border border-[#E7E5E4] rounded-md px-2.5 py-1 tabular-nums">
            {formatReservationCode(data.publicToken)}
          </span>
        </div>
      </header>

      <main className="max-w-4xl mx-auto px-4 py-5 space-y-4">
        <GuestCountdownBanner
          status={effectiveStatus}
          holdExpiresAt={data.holdExpiresAt}
          serverNowMs={serverNowMs}
          onExpired={() => setExpiredLocally(true)}
        />

        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4 items-start">
          {/* Left Column: Villa & Amount Summary + Policy */}
          <div className="space-y-4">
            <section className="bg-white border border-[#E7E5E4] rounded-2xl p-5 space-y-4">
              <div>
                <h1 className="text-xl font-bold text-[#1C1917]">{data.propertyName}</h1>
                <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-[#57534E] mt-1">
                  <span className="inline-flex items-center gap-1">
                    <MapPin size={13} />
                    {data.district}
                  </span>
                  <span className="inline-flex items-center gap-1 tabular-nums">
                    <CalendarDays size={13} />
                    {formatTrRange(data.checkIn, data.checkOut)}
                  </span>
                </div>
              </div>

              <div className="divide-y divide-[#E7E5E4] border-t border-b border-[#E7E5E4] text-sm">
                <div className="flex justify-between py-2.5">
                  <span className="text-[#57534E]">Misafir</span>
                  <span className="font-semibold text-[#1C1917]">{data.guestName}</span>
                </div>
                <div className="flex justify-between py-2.5">
                  <span className="text-[#57534E]">Toplam Tutar</span>
                  <span className="font-bold text-[#1C1917] tabular-nums">
                    {formatTry(data.totalAmountTry)}
                  </span>
                </div>
                <div className="flex justify-between py-2.5">
                  <span className="text-[#57534E]">Ödenen</span>
                  <span className="font-bold text-[#14532D] tabular-nums">
                    {formatTry(data.paidAmountTry)}
                  </span>
                </div>
                <div className="flex justify-between py-2.5">
                  <span className="text-[#57534E]">Kalan Tutar</span>
                  <span className="font-bold text-[#1E40AF] tabular-nums">
                    {formatTry(data.remainingAmountTry)}
                  </span>
                </div>
              </div>

              <p className="text-xs text-[#57534E] bg-[#FAFAF9] border border-[#E7E5E4] rounded-lg px-3 py-2">
                Kapora dışında ek veya gizli ücret talep edilmez.
              </p>
            </section>

            <GuestPolicyCard
              checkIn={data.checkIn}
              totalAmountTry={data.totalAmountTry}
              cancellationPolicy={data.cancellationPolicy}
            />
          </div>

          {/* Right Column: IBAN Payment Module (hidden on EXPIRED / CANCELLED) */}
          <div className="space-y-4">
            {!hideIban && (
              <GuestIbanCard
                accountHolder={data.accountHolder}
                businessName={data.businessName}
                ibanInfo={data.ibanInfo}
                publicToken={data.publicToken}
              />
            )}

            {/* Desktop inline WhatsApp CTA */}
            <div className="hidden lg:block">
              <a
                href={waHref}
                target="_blank"
                rel="noopener noreferrer"
                className="w-full min-h-[48px] rounded-xl bg-[#14532D] hover:bg-[#166534] text-white text-sm font-bold flex items-center justify-center gap-2 transition-colors"
              >
                <MessageCircle size={18} />
                <span>WhatsApp&apos;tan Dekont Gönder / İletişime Geç</span>
              </a>
            </div>
          </div>
        </div>
      </main>

      {/* Mobile Fixed Bottom WhatsApp CTA */}
      <div className="lg:hidden fixed bottom-0 inset-x-0 z-30 bg-white border-t border-[#E7E5E4] px-3 py-3 pb-[max(0.75rem,env(safe-area-inset-bottom))]">
        <a
          href={waHref}
          target="_blank"
          rel="noopener noreferrer"
          className="w-full min-h-[48px] px-3 rounded-xl bg-[#14532D] hover:bg-[#166534] text-white text-xs sm:text-sm font-bold flex items-center justify-center gap-1.5 whitespace-nowrap"
        >
          <MessageCircle size={16} className="shrink-0" />
          <span>WhatsApp&apos;tan Dekont Gönder / İletişime Geç</span>
        </a>
      </div>
    </div>
  );
}
