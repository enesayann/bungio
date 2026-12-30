import { ShieldCheck } from "lucide-react";
import { getCancelDeadlineDate } from "@/lib/dates";

interface GuestPolicyCardProps {
  checkIn: string;
}

export function GuestPolicyCard({ checkIn }: GuestPolicyCardProps) {
  const deadline = getCancelDeadlineDate(checkIn);

  return (
    <section className="bg-white border border-[#E7E5E4] rounded-2xl p-5 space-y-2.5">
      <div className="flex items-center gap-2">
        <ShieldCheck size={18} className="text-[#14532D]" />
        <h2 className="text-sm font-bold text-[#1C1917]">İptal Politikası</h2>
      </div>
      <div className="space-y-1.5 text-xs text-[#57534E] leading-relaxed">
        <p>
          <strong className="text-[#1C1917] tabular-nums">{deadline}</strong> tarihine kadar (girişe 7 gün ve
          üzeri) yapılan iptallerde <strong className="text-[#14532D]">%100 iade</strong> uygulanır.
        </p>
        <p>
          <strong className="text-[#1C1917] tabular-nums">{deadline}</strong> sonrasında (7 günden az kala)
          yapılan iptallerde ilk ödemenin <strong className="text-[#1C1917]">%50&apos;si kesilir</strong>.
        </p>
      </div>
    </section>
  );
}
