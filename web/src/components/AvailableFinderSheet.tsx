"use client";

import { useState } from "react";
import { Building2, Search, Users } from "lucide-react";
import { BottomSheet } from "@/components/BottomSheet";
import { ApiClientError, apiRequest } from "@/lib/api";
import { addDays, formatDateRangeTr, todayIstanbul } from "@/lib/dates";
import { formatTry } from "@/lib/format";
import type { AvailablePropertiesResponse, AvailablePropertyOption } from "@/lib/types";

interface AvailableFinderSheetProps {
  open: boolean;
  businessId: string;
  onClose: () => void;
  onPickProperty: (option: AvailablePropertyOption, checkIn: string, checkOut: string) => void;
}

export function AvailableFinderSheet({
  open,
  businessId,
  onClose,
  onPickProperty,
}: AvailableFinderSheetProps) {
  const today = todayIstanbul();
  const [checkIn, setCheckIn] = useState(today);
  const [checkOut, setCheckOut] = useState(addDays(today, 2));
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<AvailablePropertiesResponse | null>(null);

  async function handleSearch(e: React.FormEvent) {
    e.preventDefault();
    if (loading) return;
    setError(null);
    setLoading(true);
    try {
      const qs = new URLSearchParams({ checkIn, checkOut });
      if (businessId) qs.set("businessId", businessId);
      const data = await apiRequest<AvailablePropertiesResponse>(`/api/proxy/properties/available?${qs}`);
      setResult(data);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Boş villalar sorgulanamadı.");
      setResult(null);
    } finally {
      setLoading(false);
    }
  }

  return (
    <BottomSheet
      open={open}
      title="Boş Villa Bul"
      subtitle="Giriş–çıkış tarihlerini girin, müsait bungalovları işletme adıyla görün"
      onClose={onClose}
    >
      <form onSubmit={handleSearch} className="space-y-3">
        <div className="grid grid-cols-2 gap-2.5">
          <div>
            <label htmlFor="find-in" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Giriş Tarihi
            </label>
            <input
              id="find-in"
              type="date"
              required
              min={today}
              value={checkIn}
              onChange={(e) => {
                const nextIn = e.target.value;
                setCheckIn(nextIn);
                if (checkOut <= nextIn) {
                  setCheckOut(addDays(nextIn, 1));
                }
              }}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-sm font-mono tabular-nums"
            />
          </div>

          <div>
            <label htmlFor="find-out" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Çıkış Tarihi
            </label>
            <input
              id="find-out"
              type="date"
              required
              min={addDays(checkIn, 1)}
              value={checkOut}
              onChange={(e) => setCheckOut(e.target.value)}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-sm font-mono tabular-nums"
            />
          </div>
        </div>

        <button
          type="submit"
          disabled={loading}
          className="w-full min-h-[46px] flex items-center justify-center gap-2 rounded-md bg-[#14532d] hover:bg-[#166534] disabled:opacity-60 text-white text-sm font-semibold"
        >
          <Search size={16} />
          <span>{loading ? "Aranıyor..." : "Boşlukları Göster"}</span>
        </button>
      </form>

      {error && (
        <div className="mt-3 rounded-md border border-red-300 bg-red-50 px-3 py-2 text-sm text-red-800">
          {error}
        </div>
      )}

      {result && (
        <div className="mt-4 space-y-2.5">
          <div className="text-xs font-semibold text-[#57534e]">
            {formatDateRangeTr(result.checkIn, result.checkOut)} ({result.nights} gece) —{" "}
            {result.properties.length} müsait bungalov
          </div>

          {result.properties.length === 0 ? (
            <div className="rounded-md border border-[#e7e5e4] bg-[#fafaf9] px-3 py-6 text-center text-sm text-[#57534e]">
              Bu tarih aralığında boş bungalov bulunamadı.
            </div>
          ) : (
            <ul className="space-y-2">
              {result.properties.map((item) => (
                <li
                  key={item.id}
                  className="rounded-md border border-[#e7e5e4] bg-white p-3 flex flex-col gap-2"
                >
                  <div className="flex items-start justify-between gap-2">
                    <div className="min-w-0">
                      <div className="text-sm font-bold text-[#1c1917]">{item.name}</div>
                      <div className="flex items-center gap-1.5 text-xs text-[#57534e] mt-0.5">
                        <Building2 size={13} className="shrink-0" />
                        <span className="truncate font-medium text-[#14532d]">{item.businessName}</span>
                      </div>
                      <div className="flex items-center gap-2 text-xs text-[#57534e] mt-1">
                        <span className="inline-flex items-center gap-1">
                          <Users size={12} /> {item.maxGuests} kişi
                        </span>
                        <span>·</span>
                        <span className="font-mono tabular-nums">{formatTry(item.nightlyRateTry)}/gece</span>
                      </div>
                    </div>

                    <div className="text-right shrink-0">
                      <div className="text-[10px] text-[#57534e]">Önerilen Toplam</div>
                      <div className="text-sm font-bold font-mono tabular-nums text-[#1c1917]">
                        {formatTry(item.suggestedTotalTry)}
                      </div>
                    </div>
                  </div>

                  <button
                    type="button"
                    onClick={() => onPickProperty(item, result.checkIn, result.checkOut)}
                    className="w-full min-h-[44px] rounded-md border border-[#14532d] bg-[#f0fdf4] hover:bg-[#dcfce7] text-[#14532d] text-xs font-bold"
                  >
                    Bu tarihlere rezervasyon aç
                  </button>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </BottomSheet>
  );
}
