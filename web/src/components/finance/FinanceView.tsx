"use client";

import { useCallback, useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { ChevronLeft, ChevronRight, Download, LogOut, Plus, Trash2 } from "lucide-react";
import { ApiClientError, apiRequest } from "@/lib/api";
import { addMonths, formatMonthTitleTr, parseYmd, todayIstanbul } from "@/lib/dates";
import { formatTry } from "@/lib/format";
import { DesktopTopNav } from "@/components/layout/DesktopTopNav";
import { MobileBottomNav } from "@/components/layout/MobileBottomNav";
import { AppDrawer } from "@/components/ui/drawer";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import type { Business, ExpenseCategory, FinanceSummary, Property } from "@/lib/types";

const CATEGORY_LABELS: Record<ExpenseCategory, string> = {
  CLEANING: "Temizlik",
  UTILITIES: "Elektrik / Su / Doğalgaz",
  MAINTENANCE: "Bakım / Tadilat",
  SUPPLIES: "Malzeme / Odun",
  OTHER: "Diğer",
};

export function FinanceView() {
  const router = useRouter();
  const initialToday = todayIstanbul();
  const parsed = parseYmd(initialToday);

  const [year, setYear] = useState(parsed.year);
  const [month, setMonth] = useState(parsed.month);
  const [selectedBusinessId, setSelectedBusinessId] = useState("");
  const [businesses, setBusinesses] = useState<Business[]>([]);
  const [properties, setProperties] = useState<Property[]>([]);
  const [summary, setSummary] = useState<FinanceSummary | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  // Add Expense Drawer
  const [expOpen, setExpOpen] = useState(false);
  const [expDate, setExpDate] = useState(initialToday);
  const [expPropId, setExpPropId] = useState("");
  const [expCat, setExpCat] = useState<ExpenseCategory>("CLEANING");
  const [expAmount, setExpAmount] = useState("");
  const [expDesc, setExpDesc] = useState("");
  const [busy, setBusy] = useState(false);

  const monthKey = `${year}-${String(month).padStart(2, "0")}`;

  const loadSummary = useCallback(async () => {
    const qs = new URLSearchParams({ month: monthKey });
    if (selectedBusinessId) qs.set("businessId", selectedBusinessId);
    const data = await apiRequest<FinanceSummary>(`/api/proxy/finance/summary?${qs}`);
    setSummary(data);
    setError(null);
  }, [monthKey, selectedBusinessId]);

  useEffect(() => {
    let active = true;
    Promise.all([
      apiRequest<Business[]>("/api/proxy/businesses"),
      apiRequest<Property[]>("/api/proxy/properties?activeOnly=false"),
    ])
      .then(([biz, props]) => {
        if (!active) return;
        setBusinesses(biz);
        setProperties(props);
      })
      .catch((err) => {
        if (!active) return;
        if (err instanceof ApiClientError && err.status === 401) {
          router.replace("/login");
        }
      });
    return () => {
      active = false;
    };
  }, [router]);

  useEffect(() => {
    let active = true;
    const qs = new URLSearchParams({ month: monthKey });
    if (selectedBusinessId) qs.set("businessId", selectedBusinessId);
    apiRequest<FinanceSummary>(`/api/proxy/finance/summary?${qs}`)
      .then((data) => {
        if (!active) return;
        setSummary(data);
        setError(null);
      })
      .catch((err) => {
        if (!active) return;
        if (err instanceof ApiClientError && err.status === 401) {
          router.replace("/login");
          return;
        }
        setError(err instanceof ApiClientError ? err.message : "Kasa verileri yüklenemedi.");
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [monthKey, router, selectedBusinessId]);

  async function handleAddExpense(e: React.FormEvent) {
    e.preventDefault();
    if (busy) return;
    const amount = Number(expAmount.replace(",", "."));
    if (!Number.isFinite(amount) || amount <= 0) {
      setError("Lütfen 0'dan büyük bir gider tutarı girin.");
      return;
    }
    if (!expDesc.trim()) {
      setError("Lütfen kısa bir açıklama girin.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const targetBiz =
        (expPropId ? properties.find((p) => p.id === expPropId)?.businessId : selectedBusinessId) ||
        businesses[0]?.id;
      await apiRequest("/api/proxy/finance/expenses", {
        method: "POST",
        body: {
          businessId: targetBiz,
          propertyId: expPropId || null,
          expenseDate: expDate,
          category: expCat,
          amountTry: Number(amount.toFixed(2)),
          description: expDesc.trim(),
        },
      });
      setExpAmount("");
      setExpDesc("");
      setExpOpen(false);
      await loadSummary();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Gider kaydedilemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function handleDeleteExpense(id: string) {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await apiRequest(`/api/proxy/finance/expenses/${id}`, { method: "DELETE" });
      await loadSummary();
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Gider silinemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function handleLogout() {
    await apiRequest("/api/auth/logout", { method: "POST" }).catch(() => {});
    router.replace("/login");
    router.refresh();
  }

  const csvQs = new URLSearchParams({ month: monthKey });
  if (selectedBusinessId) csvQs.set("businessId", selectedBusinessId);
  const csvHref = `/api/proxy/finance/export.csv?${csvQs}`;

  return (
    <div className="min-h-dvh bg-[#FAFAF9] flex flex-col">
      <DesktopTopNav onNewReservation={() => router.push("/calendar")} />

      <header className="lg:hidden sticky top-0 z-30 bg-white border-b border-[#E7E5E4] px-3 h-[52px] flex items-center justify-between gap-2">
        <span className="text-base font-bold text-[#1C1917]">Aylık Kasa &amp; Giderler</span>
        <button
          type="button"
          onClick={handleLogout}
          aria-label="Çıkış Yap"
          className="w-9 h-9 rounded-lg border border-[#E7E5E4] bg-white text-[#57534E] flex items-center justify-center cursor-pointer"
        >
          <LogOut size={17} />
        </button>
      </header>

      <main className="flex-1 w-full max-w-[1040px] mx-auto px-3 lg:px-6 py-3 lg:py-5 pb-[88px] lg:pb-8 space-y-4">
        {/* Month Switcher + Optional Business Filter + CSV Export */}
        <section className="bg-white border border-[#E7E5E4] rounded-xl p-3 flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={() => {
                const prev = addMonths(year, month, -1);
                setYear(prev.year);
                setMonth(prev.month);
              }}
              aria-label="Önceki ay"
              className="w-9 h-9 rounded-lg border border-[#D6D3D1] bg-white flex items-center justify-center cursor-pointer"
            >
              <ChevronLeft size={16} />
            </button>
            <span className="text-sm font-bold text-[#1C1917] px-2 tabular-nums">
              {formatMonthTitleTr(year, month)}
            </span>
            <button
              type="button"
              onClick={() => {
                const next = addMonths(year, month, 1);
                setYear(next.year);
                setMonth(next.month);
              }}
              aria-label="Sonraki ay"
              className="w-9 h-9 rounded-lg border border-[#D6D3D1] bg-white flex items-center justify-center cursor-pointer"
            >
              <ChevronRight size={16} />
            </button>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {businesses.length >= 2 && (
              <select
                aria-label="İşletme filtresi"
                value={selectedBusinessId}
                onChange={(e) => setSelectedBusinessId(e.target.value)}
                className="min-h-[38px] rounded-lg border border-[#D6D3D1] bg-white px-2.5 text-xs font-bold text-[#1C1917]"
              >
                <option value="">Tüm İşletmeler</option>
                {businesses.map((b) => (
                  <option key={b.id} value={b.id}>
                    {b.name}
                  </option>
                ))}
              </select>
            )}

            <a
              href={csvHref}
              className="min-h-[38px] px-3 rounded-lg border border-[#D6D3D1] bg-white hover:bg-[#F5F5F4] text-xs font-bold text-[#1C1917] inline-flex items-center gap-1.5"
            >
              <Download size={14} />
              <span>CSV İndir</span>
            </a>

            <Button size="sm" onClick={() => setExpOpen(true)} className="min-h-[38px] text-xs">
              <Plus size={14} />
              <span>Gider Ekle</span>
            </Button>
          </div>
        </section>

        {error && (
          <div role="alert" className="rounded-xl border border-red-300 bg-red-50 px-3.5 py-2.5 text-sm text-red-800">
            {error}
          </div>
        )}

        {loading && !summary ? (
          <div className="bg-white border border-[#E7E5E4] rounded-xl py-12 text-center text-sm text-[#57534E]">
            Kasa özeti yükleniyor...
          </div>
        ) : summary ? (
          <>
            {/* Flat 3-box summary */}
            <section className="grid grid-cols-1 sm:grid-cols-3 gap-3">
              <div className="bg-white border border-[#86EFAC] rounded-xl p-4 space-y-1">
                <div className="text-xs font-semibold text-[#14532D]">Tahsilat</div>
                <div className="text-xl font-extrabold text-[#14532D] tabular-nums">
                  {formatTry(summary.totalCollectedTry)}
                </div>
                <div className="text-[11px] text-[#57534E] tabular-nums">
                  Banka: {formatTry(summary.bankCollectedTry)} · Nakit: {formatTry(summary.cashCollectedTry)}
                </div>
              </div>

              <div className="bg-white border border-[#E7E5E4] rounded-xl p-4 space-y-1">
                <div className="text-xs font-semibold text-[#57534E]">Toplam Gider</div>
                <div className="text-xl font-extrabold text-[#B91C1C] tabular-nums">
                  {formatTry(summary.totalExpensesTry)}
                </div>
                <div className="text-[11px] text-[#57534E] tabular-nums">
                  {summary.expenses.length} gider kaydı
                </div>
              </div>

              <div className="bg-white border border-[#14532D]/30 rounded-xl p-4 space-y-1">
                <div className="text-xs font-semibold text-[#1C1917]">Net Kasa</div>
                <div className="text-xl font-extrabold text-[#1C1917] tabular-nums">
                  {formatTry(summary.netCashflowTry)}
                </div>
                <div className="text-[11px] text-[#57534E] tabular-nums">
                  Doluluk: %{summary.occupancyPercent} ({summary.occupiedNights}/{summary.availableNights} gece)
                </div>
              </div>
            </section>

            {/* Per-Property Breakdown */}
            <section className="bg-white border border-[#E7E5E4] rounded-xl overflow-hidden">
              <div className="px-4 py-3 border-b border-[#E7E5E4] bg-[#FAFAF9]">
                <h2 className="text-xs font-bold text-[#1C1917] uppercase tracking-wide">
                  Tesis Bazlı Özet ({summary.confirmedBookings} kesin kayıt)
                </h2>
              </div>
              {summary.byProperty.length === 0 ? (
                <div className="px-4 py-8 text-center text-xs text-[#57534E]">
                  Bu ayda kayıtlı tesis verisi yok.
                </div>
              ) : (
                <ul className="divide-y divide-[#E7E5E4]">
                  {summary.byProperty.map((row) => (
                    <li
                      key={row.propertyId}
                      className="px-4 py-3 flex items-center justify-between gap-3 text-xs"
                    >
                      <div className="min-w-0">
                        <div className="font-bold text-[#1C1917] truncate">{row.propertyName}</div>
                        <div className="text-[#57534E] tabular-nums mt-0.5">
                          {row.confirmedBookings} kayıt · {row.occupiedNights} gece dolu
                        </div>
                      </div>
                      <div className="text-right shrink-0 tabular-nums space-y-0.5">
                        <div className="font-bold text-[#14532D]">+{formatTry(row.collectedTry)}</div>
                        {row.expensesTry > 0 && (
                          <div className="text-[#B91C1C]">-{formatTry(row.expensesTry)}</div>
                        )}
                      </div>
                    </li>
                  ))}
                </ul>
              )}
            </section>

            {/* Monthly Expenses List */}
            <section className="bg-white border border-[#E7E5E4] rounded-xl overflow-hidden">
              <div className="px-4 py-3 border-b border-[#E7E5E4] bg-[#FAFAF9] flex items-center justify-between">
                <h2 className="text-xs font-bold text-[#1C1917] uppercase tracking-wide">
                  Giderler ({summary.expenses.length})
                </h2>
              </div>
              {summary.expenses.length === 0 ? (
                <div className="px-4 py-8 text-center text-xs text-[#57534E]">
                  Bu ay henüz gider girilmemiş. Temizlik, odun veya elektrik masraflarını ekleyebilirsiniz.
                </div>
              ) : (
                <ul className="divide-y divide-[#E7E5E4]">
                  {summary.expenses.map((exp) => (
                    <li
                      key={exp.id}
                      className="px-4 py-3 flex items-center justify-between gap-3 text-xs"
                    >
                      <div className="min-w-0">
                        <div className="font-bold text-[#1C1917] truncate">{exp.description}</div>
                        <div className="text-[#57534E] tabular-nums mt-0.5">
                          {exp.expenseDate} · {CATEGORY_LABELS[exp.category]} · {exp.propertyName || "Genel"}
                        </div>
                      </div>
                      <div className="flex items-center gap-2 shrink-0">
                        <span className="font-bold text-[#B91C1C] tabular-nums">
                          -{formatTry(exp.amountTry)}
                        </span>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void handleDeleteExpense(exp.id)}
                          aria-label="Gideri sil"
                          className="w-8 h-8 rounded-lg border border-[#E7E5E4] text-[#78716C] hover:text-red-700 hover:border-red-200 flex items-center justify-center cursor-pointer"
                        >
                          <Trash2 size={14} />
                        </button>
                      </div>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          </>
        ) : null}
      </main>

      <MobileBottomNav onNewReservation={() => router.push("/calendar")} />

      <AppDrawer
        open={expOpen}
        onOpenChange={setExpOpen}
        title="Gider Ekle"
        subtitle={formatMonthTitleTr(year, month)}
        footer={
          <Button type="submit" form="add-expense-form" size="lg" disabled={busy} className="w-full">
            {busy ? "Kaydediliyor..." : "Gideri Kaydet"}
          </Button>
        }
      >
        <form id="add-expense-form" onSubmit={handleAddExpense} className="space-y-3">
          <div>
            <label htmlFor="exp-desc" className="block text-xs font-semibold text-[#1C1917] mb-1">
              Açıklama
            </label>
            <Input
              id="exp-desc"
              required
              value={expDesc}
              onChange={(e) => setExpDesc(e.target.value)}
              placeholder="Örn: Villa 1 temizlik ücreti"
            />
          </div>

          <div className="grid grid-cols-2 gap-2.5">
            <div>
              <label htmlFor="exp-amount" className="block text-xs font-semibold text-[#1C1917] mb-1">
                Tutar (₺)
              </label>
              <Input
                id="exp-amount"
                type="text"
                inputMode="decimal"
                required
                value={expAmount}
                onChange={(e) => setExpAmount(e.target.value)}
                placeholder="750"
                className="font-bold tabular-nums"
              />
            </div>
            <div>
              <label htmlFor="exp-date" className="block text-xs font-semibold text-[#1C1917] mb-1">
                Tarih
              </label>
              <Input
                id="exp-date"
                type="date"
                required
                value={expDate}
                onChange={(e) => setExpDate(e.target.value)}
                className="tabular-nums"
              />
            </div>
          </div>

          <div className="grid grid-cols-2 gap-2.5">
            <div>
              <label htmlFor="exp-cat" className="block text-xs font-semibold text-[#1C1917] mb-1">
                Kategori
              </label>
              <select
                id="exp-cat"
                value={expCat}
                onChange={(e) => setExpCat(e.target.value as ExpenseCategory)}
                className="w-full min-h-[46px] rounded-lg border border-[#D6D3D1] bg-white px-2.5 text-[16px]"
              >
                {(Object.keys(CATEGORY_LABELS) as ExpenseCategory[]).map((k) => (
                  <option key={k} value={k}>
                    {CATEGORY_LABELS[k]}
                  </option>
                ))}
              </select>
            </div>
            <div>
              <label htmlFor="exp-prop" className="block text-xs font-semibold text-[#1C1917] mb-1">
                Tesis (opsiyonel)
              </label>
              <select
                id="exp-prop"
                value={expPropId}
                onChange={(e) => setExpPropId(e.target.value)}
                className="w-full min-h-[46px] rounded-lg border border-[#D6D3D1] bg-white px-2.5 text-[16px]"
              >
                <option value="">Genel</option>
                {properties.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.name}
                  </option>
                ))}
              </select>
            </div>
          </div>
        </form>
      </AppDrawer>
    </div>
  );
}
