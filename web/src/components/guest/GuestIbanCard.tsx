"use client";

import { useState } from "react";
import { Check, Copy, Landmark } from "lucide-react";
import { formatReservationCode } from "@/lib/status";

interface GuestIbanCardProps {
  accountHolder: string | null;
  businessName: string;
  ibanInfo: string | null;
  publicToken: string;
}

export function GuestIbanCard({
  accountHolder,
  businessName,
  ibanInfo,
  publicToken,
}: GuestIbanCardProps) {
  const [copiedField, setCopiedField] = useState<"iban" | "code" | null>(null);
  const code = formatReservationCode(publicToken);

  async function copyValue(field: "iban" | "code", text: string) {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedField(field);
      setTimeout(() => setCopiedField((cur) => (cur === field ? null : cur)), 2500);
    } catch {
      // Ignore clipboard failure
    }
  }

  return (
    <section className="bg-white border border-[#E7E5E4] rounded-2xl p-5 space-y-4">
      <div className="flex items-center gap-2">
        <div className="w-8 h-8 rounded-lg bg-[#DCFCE7] text-[#14532D] flex items-center justify-center">
          <Landmark size={17} />
        </div>
        <h2 className="text-base font-bold text-[#1C1917]">Ödeme (Havale / EFT) Bilgileri</h2>
      </div>

      <div>
        <div className="text-[11px] font-semibold uppercase tracking-wide text-[#57534E]">
          Alıcı Unvanı
        </div>
        <div className="text-base font-bold text-[#1C1917] mt-0.5">
          {accountHolder || businessName}
        </div>
      </div>

      {ibanInfo ? (
        <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] p-3 space-y-2">
          <div className="text-[11px] font-semibold text-[#57534E]">IBAN</div>
          <div className="font-mono text-sm font-semibold text-[#1C1917] break-all tabular-nums">
            {ibanInfo}
          </div>
          <button
            type="button"
            onClick={() => copyValue("iban", ibanInfo)}
            className="w-full min-h-[42px] rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] text-xs font-bold text-[#1C1917] inline-flex items-center justify-center gap-1.5 cursor-pointer"
          >
            {copiedField === "iban" ? (
              <>
                <Check size={15} className="text-[#14532D]" />
                <span className="text-[#14532D]">Kopyalandı ✓</span>
              </>
            ) : (
              <>
                <Copy size={15} />
                <span>IBAN&apos;ı Kopyala</span>
              </>
            )}
          </button>
        </div>
      ) : (
        <p className="text-xs text-[#57534E] rounded-lg bg-[#FAFAF9] border border-[#E7E5E4] px-3 py-2.5">
          IBAN bilgisi için lütfen aşağıdaki WhatsApp butonu üzerinden işletme ile iletişime geçin.
        </p>
      )}

      <div className="rounded-xl border border-[#E7E5E4] bg-[#FAFAF9] p-3 space-y-2">
        <div className="text-[11px] font-semibold text-[#57534E]">
          Havale Açıklaması (Rezervasyon Kodu)
        </div>
        <div className="font-mono text-sm font-bold text-[#14532D] tabular-nums">{code}</div>
        <button
          type="button"
          onClick={() => copyValue("code", code)}
          className="w-full min-h-[42px] rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] text-xs font-bold text-[#1C1917] inline-flex items-center justify-center gap-1.5 cursor-pointer"
        >
          {copiedField === "code" ? (
            <>
              <Check size={15} className="text-[#14532D]" />
              <span className="text-[#14532D]">Kopyalandı ✓</span>
            </>
          ) : (
            <>
              <Copy size={15} />
              <span>Kodu Kopyala</span>
            </>
          )}
        </button>
      </div>
    </section>
  );
}
