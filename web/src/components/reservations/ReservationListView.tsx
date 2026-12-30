"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { useRouter } from "next/navigation";
import { Building2, LogOut, Search } from "lucide-react";
import { ApiClientError, apiRequest } from "@/lib/api";
import { addDays, formatTrRange, todayIstanbul } from "@/lib/dates";
import { formatTry } from "@/lib/format";
import { RESERVATION_STATUS_STYLES, formatReservationCode } from "@/lib/status";
import { DesktopTopNav } from "@/components/layout/DesktopTopNav";
import { MobileBottomNav } from "@/components/layout/MobileBottomNav";
import { QuickHoldDrawer } from "@/components/calendar/QuickHoldDrawer";
import { DepositPaymentDrawer } from "@/components/calendar/DepositPaymentDrawer";
import { Badge } from "@/components/ui/badge";
import { Input } from "@/components/ui/input";
import { cn } from "@/lib/utils";
import type { Property, Reservation } from "@/lib/types";

type StatusFilter = "ALL" | "HOLD" | "CONFIRMED" | "PAID_IN_FULL" | "INACTIVE";

const STATUS_TABS: Array<{ value: StatusFilter; label: string }> = [
  { value: "ALL", label: "Tümü" },
  { value: "HOLD", label: "HOLD" },
  { value: "CONFIRMED", label: "Onaylı" },
  { value: "PAID_IN_FULL", label: "Tam Ödendi" },
  { value: "INACTIVE", label: "İptal / Süresi Dolan" },
];

export function ReservationListView() {
  const router = useRouter();
  const [query, setQuery] = useState("");
  const [statusFilter, setStatusFilter] = useState<StatusFilter>("ALL");
  const [reservations, setReservations] = useState<Reservation[]>([]);
  const [properties, setProperties] = useState<Property[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [quickHoldOpen, setQuickHoldOpen] = useState<number | null>(null);
  const [detailCtx, setDetailCtx] = useState<{
    reservation: Reservation;
    property: Property | null;
    key: number;
  } | null>(null);

  const loadData = useCallback(async () => {
    const [resList, propList] = await Promise.all([
      apiRequest<Reservation[]>("/api/proxy/reservations?limit=200"),
      apiRequest<Property[]>("/api/proxy/properties?activeOnly=false"),
    ]);
    setReservations(resList);
    setProperties(propList);
    setError(null);
  }, []);

  useEffect(() => {
    let active = true;
    Promise.all([
      apiRequest<Reservation[]>("/api/proxy/reservations?limit=200"),
      apiRequest<Property[]>("/api/proxy/properties?activeOnly=false"),
    ])
      .then(([resList, propList]) => {
        if (!active) return;
        setReservations(resList);
        setProperties(propList);
        setError(null);
      })
      .catch((err) => {
        if (!active) return;
        if (err instanceof ApiClientError && err.status === 401) {
          router.replace("/login");
          return;
        }
        setError(err instanceof ApiClientError ? err.message : "Rezervasyonlar yüklenemedi.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [router]);

  async function refresh() {
    try {
      await loadData();
    } catch (err) {
      if (err instanceof ApiClientError && err.status === 401) {
        router.replace("/login");
        return;
      }
      setError(err instanceof ApiClientError ? err.message : "Liste yenilenemedi.");
    }
  }

  async function handleLogout() {
    await apiRequest("/api/auth/logout", { method: "POST" }).catch(() => {});
    router.replace("/login");
    router.refresh();
  }

  const propertyMap = useMemo(() => {
    const map = new Map<string, Property>();
    for (const p of properties) map.set(p.id, p);
    return map;
  }, [properties]);

  const filtered = useMemo(() => {
    const q = query.trim().toLocaleLowerCase("tr-TR");
    return reservations.filter((r) => {
      if (statusFilter === "HOLD" && r.status !== "HOLD") return false;
      if (statusFilter === "CONFIRMED" && r.status !== "CONFIRMED") return false;
      if (statusFilter === "PAID_IN_FULL" && r.status !== "PAID_IN_FULL") return false;
      if (statusFilter === "INACTIVE" && r.status !== "CANCELLED" && r.status !== "EXPIRED") {
        return false;
      }
      if (!q) return true;
      const propName = propertyMap.get(r.propertyId)?.name ?? "";
      return (
        r.guestName.toLocaleLowerCase("tr-TR").includes(q) ||
        r.guestPhone.toLocaleLowerCase("tr-TR").includes(q) ||
        propName.toLocaleLowerCase("tr-TR").includes(q) ||
        formatReservationCode(r.publicToken).toLocaleLowerCase("tr-TR").includes(q)
      );
    });
  }, [propertyMap, query, reservations, statusFilter]);

  return (
    <div className="min-h-dvh bg-[#FAFAF9] flex flex-col">
      <DesktopTopNav onNewReservation={() => setQuickHoldOpen(Date.now())} />

      <header className="lg:hidden sticky top-0 z-30 bg-white border-b border-[#E7E5E4] px-3 h-[52px] flex items-center justify-between gap-2">
        <span className="text-base font-bold text-[#1C1917]">Rezervasyonlar</span>
        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => router.push("/calendar")}
            aria-label="Takvime dön"
            className="w-9 h-9 rounded-lg border border-[#E7E5E4] bg-white text-[#57534E] flex items-center justify-center cursor-pointer"
          >
            <Building2 size={17} />
          </button>
          <button
            type="button"
            onClick={handleLogout}
            aria-label="Çıkış Yap"
            className="w-9 h-9 rounded-lg border border-[#E7E5E4] bg-white text-[#57534E] flex items-center justify-center cursor-pointer"
          >
            <LogOut size={17} />
          </button>
        </div>
      </header>

      <main className="flex-1 w-full max-w-[1040px] mx-auto px-3 lg:px-6 py-3 lg:py-5 pb-[80px] lg:pb-8 space-y-3">
        <div className="bg-white border border-[#E7E5E4] rounded-xl p-3 space-y-2.5">
          <div className="relative">
            <Search
              size={16}
              className="absolute left-3 top-1/2 -translate-y-1/2 text-[#57534E] pointer-events-none"
            />
            <Input
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Misafir, telefon, villa veya kod ara..."
              className="pl-9"
            />
          </div>

          <div className="flex items-center gap-1.5 overflow-x-auto pb-0.5">
            {STATUS_TABS.map((t) => (
              <button
                key={t.value}
                type="button"
                onClick={() => setStatusFilter(t.value)}
                className={cn(
                  "min-h-[36px] px-3 rounded-full text-xs font-semibold whitespace-nowrap border shrink-0 cursor-pointer",
                  statusFilter === t.value
                    ? "bg-[#14532D] border-[#14532D] text-white"
                    : "bg-white border-[#D6D3D1] text-[#57534E] hover:bg-[#F5F5F4]"
                )}
              >
                {t.label}
              </button>
            ))}
          </div>
        </div>

        {error && (
          <div role="alert" className="rounded-xl border border-red-300 bg-red-50 px-3.5 py-2.5 text-sm text-red-800">
            {error}
          </div>
        )}

        {loading ? (
          <div className="bg-white border border-[#E7E5E4] rounded-xl py-12 text-center text-sm text-[#57534E]">
            Rezervasyonlar yükleniyor...
          </div>
        ) : filtered.length === 0 ? (
          <div className="bg-white border border-[#E7E5E4] rounded-xl py-12 text-center text-sm text-[#57534E]">
            Aramaya uygun rezervasyon bulunamadı.
          </div>
        ) : (
          <ul className="space-y-2">
            {filtered.map((res) => {
              const prop = propertyMap.get(res.propertyId) ?? null;
              const style = RESERVATION_STATUS_STYLES[res.status];
              return (
                <li key={res.id}>
                  <button
                    type="button"
                    onClick={() => setDetailCtx({ reservation: res, property: prop, key: Date.now() })}
                    className="w-full text-left bg-white border border-[#E7E5E4] hover:border-[#D6D3D1] rounded-xl px-3.5 py-3 flex items-center justify-between gap-3 cursor-pointer"
                  >
                    <div className="min-w-0 space-y-1">
                      <div className="flex items-center gap-2 flex-wrap">
                        <span className="text-sm font-bold text-[#1C1917] truncate">
                          {res.guestName}
                        </span>
                        <Badge className={style.className}>{style.shortLabel}</Badge>
                      </div>
                      <div className="text-xs text-[#57534E] tabular-nums truncate">
                        {prop?.name ?? "—"} · {formatTrRange(res.checkIn, res.checkOut)}
                      </div>
                      <div className="font-mono text-[11px] text-[#78716C] tabular-nums">
                        {formatReservationCode(res.publicToken)}
                      </div>
                    </div>

                    <div className="text-right shrink-0 space-y-0.5 tabular-nums">
                      <div className="text-sm font-bold text-[#1C1917]">
                        {formatTry(res.totalAmountTry)}
                      </div>
                      {res.remainingAmountTry > 0 && res.status !== "CANCELLED" && res.status !== "EXPIRED" ? (
                        <div className="text-[11px] font-semibold text-[#1E40AF]">
                          Kalan: {formatTry(res.remainingAmountTry)}
                        </div>
                      ) : (
                        <div className="text-[11px] text-[#57534E]">
                          Ödenen: {formatTry(res.paidAmountTry)}
                        </div>
                      )}
                    </div>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </main>

      <MobileBottomNav onNewReservation={() => setQuickHoldOpen(Date.now())} />

      {quickHoldOpen !== null && (
        <QuickHoldDrawer
          key={quickHoldOpen}
          open={true}
          onOpenChange={(open) => {
            if (!open) setQuickHoldOpen(null);
          }}
          properties={properties}
          initialProperty={properties[0] ?? null}
          initialCheckIn={todayIstanbul()}
          initialCheckOut={addDays(todayIstanbul(), 2)}
          onCreated={refresh}
        />
      )}

      {detailCtx && (
        <DepositPaymentDrawer
          key={detailCtx.key}
          open={true}
          onOpenChange={(open) => {
            if (!open) setDetailCtx(null);
          }}
          reservation={detailCtx.reservation}
          property={detailCtx.property}
          onChanged={refresh}
        />
      )}
    </div>
  );
}
