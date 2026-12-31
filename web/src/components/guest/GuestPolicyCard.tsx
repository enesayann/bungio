import { ShieldCheck } from "lucide-react";
import { getCancelDeadlineDate } from "@/lib/dates";
import { formatTry } from "@/lib/format";

interface GuestPolicyCardProps {
  checkIn: string;
  totalAmountTry: number;
  cancellationPolicy: string;
}

export function GuestPolicyCard({
  checkIn,
  totalAmountTry,
  cancellationPolicy,
}: GuestPolicyCardProps) {
  const deadline = getCancelDeadlineDate(checkIn);
  // Extract backend's exact cancelDepositRatio percent (default 30% if text format changes)
  const match = cancellationPolicy.match(/%(\d+(?:\.\d+)?)/);
  const depositPercent = match ? Number(match[1]) : 30;
  const maxFeeBase = Math.round(totalAmountTry * (depositPercent / 100) * 100) / 100;
  const maxFee = Math.round(maxFeeBase * 0.5 * 100) / 100;

  return (
    <section className="bg-white border border-[#E7E5E4] rounded-2xl p-5 space-y-2.5">
      <div className="flex items-center gap-2">
        <ShieldCheck size={18} className="text-[#14532D]" />
        <h2 className="text-sm font-bold text-[#1C1917]">İptal Politikası</h2>
      </div>
      <div className="space-y-1.5 text-xs text-[#57534E] leading-relaxed">
        <p>
          <strong className="text-[#1C1917] tabular-nums">{deadline}</strong> tarihine kadar (girişe 7 gün ve
          üzeri) yapılan iptallerde <strong className="text-[#14532D]">kesinti yapılmaz (%100 iade)</strong>.
        </p>
        <p>
          <strong className="text-[#1C1917] tabular-nums">{deadline}</strong> sonrasında (7 günden az kala)
          yapılan iptallerde kesinti, ödenen tutar ile toplamın %{depositPercent}&apos;i arasındaki küçük tutarın
          yarısıdır (en fazla <strong className="text-[#1C1917] tabular-nums">{formatTry(maxFee)}</strong>).
        </p>
      </div>
    </section>
  );
}
