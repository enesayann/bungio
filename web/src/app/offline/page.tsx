"use client";

import { WifiOff } from "lucide-react";
import { Button } from "@/components/ui/button";

export default function OfflinePage() {
  return (
    <main className="min-h-dvh bg-[#FAFAF9] flex items-center justify-center px-4">
      <div className="w-full max-w-sm bg-white border border-[#E7E5E4] rounded-2xl p-6 text-center space-y-4">
        <div className="w-12 h-12 rounded-xl bg-[#FEF3C7] text-[#92400E] mx-auto flex items-center justify-center">
          <WifiOff size={24} />
        </div>
        <div className="space-y-1">
          <h1 className="text-lg font-bold text-[#1C1917]">İnternet bağlantısı yok</h1>
          <p className="text-xs text-[#57534E] leading-relaxed">
            Villagov takvim ve rezervasyon bilgilerini güncellemek için internet bağlantısı gerekiyor.
            Bağlantınız geldiğinde tekrar deneyin.
          </p>
        </div>
        <Button size="lg" className="w-full" onClick={() => window.location.reload()}>
          Yeniden Dene
        </Button>
      </div>
    </main>
  );
}
