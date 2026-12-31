"use client";

import { useState, useSyncExternalStore } from "react";
import { Check, ChevronDown, ChevronUp, Copy, LogOut, RefreshCw, Trash2 } from "lucide-react";
import { BottomSheet } from "@/components/BottomSheet";
import { ApiClientError, apiRequest } from "@/lib/api";
import { formatTry } from "@/lib/format";
import { formatTrPhoneInput } from "@/lib/whatsapp";
import type { Business, IcalFeed, IcalSyncResult, PriceOverride, Property } from "@/lib/types";

interface ManageEntitiesSheetProps {
  open: boolean;
  businesses: Business[];
  properties: Property[];
  onClose: () => void;
  onSaved: (message: string) => Promise<void>;
  onLogout?: () => void;
}

export function ManageEntitiesSheet({
  open,
  businesses,
  properties,
  onClose,
  onSaved,
  onLogout,
}: ManageEntitiesSheetProps) {
  const [tab, setTab] = useState<"business" | "property">("business");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Business form state
  const [editBizId, setEditBizId] = useState<string>("");
  const [bizName, setBizName] = useState("");
  const [bizPhone, setBizPhone] = useState("");
  const [bizIban, setBizIban] = useState("");
  const [bizHolder, setBizHolder] = useState("");

  // Property form state
  const [editPropId, setEditPropId] = useState<string>("");
  const [propBizId, setPropBizId] = useState<string>(businesses[0]?.id ?? "");
  const [propCode, setPropCode] = useState("");
  const [propName, setPropName] = useState("");
  const [propDistrict, setPropDistrict] = useState("Sapanca");
  const [propGuests, setPropGuests] = useState("4");
  const [propRate, setPropRate] = useState("9500");
  const [propWeekendRate, setPropWeekendRate] = useState("");
  const [propActive, setPropActive] = useState(true);
  const [propIcalToken, setPropIcalToken] = useState<string | null>(null);

  // Special date pricing & iCal sync panels (shown when editing an existing property)
  const [overridesOpen, setOverridesOpen] = useState(false);
  const [overrides, setOverrides] = useState<PriceOverride[]>([]);
  const [ovStart, setOvStart] = useState("");
  const [ovEnd, setOvEnd] = useState("");
  const [ovRate, setOvRate] = useState("");
  const [ovLabel, setOvLabel] = useState("");

  const [icalOpen, setIcalOpen] = useState(false);
  const [feeds, setFeeds] = useState<IcalFeed[]>([]);
  const [feedName, setFeedName] = useState("");
  const [feedUrl, setFeedUrl] = useState("");
  const [copiedIcal, setCopiedIcal] = useState(false);
  const [syncMessage, setSyncMessage] = useState<string | null>(null);

  const origin = useSyncExternalStore(
    () => () => {},
    () => window.location.origin,
    () => ""
  );

  function loadBusiness(b: Business | null) {
    setError(null);
    if (!b) {
      setEditBizId("");
      setBizName("");
      setBizPhone("");
      setBizIban("");
      setBizHolder("");
      return;
    }
    setEditBizId(b.id);
    setBizName(b.name);
    setBizPhone(b.whatsappPhone ?? "");
    setBizIban(b.ibanInfo ?? "");
    setBizHolder(b.accountHolder ?? "");
  }

  function loadProperty(p: Property | null) {
    setError(null);
    setSyncMessage(null);
    setOverridesOpen(false);
    setIcalOpen(false);
    setOverrides([]);
    setFeeds([]);
    if (!p) {
      setEditPropId("");
      setPropBizId(businesses[0]?.id ?? "");
      setPropCode("");
      setPropName("");
      setPropDistrict("Sapanca");
      setPropGuests("4");
      setPropRate("9500");
      setPropWeekendRate("");
      setPropActive(true);
      setPropIcalToken(null);
      return;
    }
    setEditPropId(p.id);
    setPropBizId(p.businessId);
    setPropCode(p.code);
    setPropName(p.name);
    setPropDistrict(p.district);
    setPropGuests(String(p.maxGuests));
    setPropRate(String(p.nightlyRateTry));
    setPropWeekendRate(p.weekendRateTry ? String(p.weekendRateTry) : "");
    setPropActive(p.active);
    setPropIcalToken(p.icalToken ?? null);
  }

  async function toggleOverridesPanel() {
    const next = !overridesOpen;
    setOverridesOpen(next);
    if (next && editPropId) {
      try {
        const list = await apiRequest<PriceOverride[]>(
          `/api/proxy/properties/${editPropId}/price-overrides`
        );
        setOverrides(list);
      } catch (err) {
        setError(err instanceof ApiClientError ? err.message : "Özel fiyatlar yüklenemedi.");
      }
    }
  }

  async function handleAddOverride(e: React.FormEvent) {
    e.preventDefault();
    if (!editPropId || busy) return;
    setError(null);
    setBusy(true);
    try {
      const created = await apiRequest<PriceOverride>(
        `/api/proxy/properties/${editPropId}/price-overrides`,
        {
          method: "POST",
          body: {
            startDate: ovStart,
            endDate: ovEnd,
            nightlyRateTry: Number(ovRate),
            label: ovLabel.trim() || "Özel dönem",
          },
        }
      );
      setOverrides((prev) => [...prev, created]);
      setOvStart("");
      setOvEnd("");
      setOvRate("");
      setOvLabel("");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Özel fiyat eklenemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function handleDeleteOverride(overrideId: string) {
    if (!editPropId || busy) return;
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/properties/${editPropId}/price-overrides/${overrideId}`, {
        method: "DELETE",
      });
      setOverrides((prev) => prev.filter((o) => o.id !== overrideId));
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Silinemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function toggleIcalPanel() {
    const next = !icalOpen;
    setIcalOpen(next);
    if (next && editPropId) {
      try {
        const list = await apiRequest<IcalFeed[]>(`/api/proxy/properties/${editPropId}/ical-feeds`);
        setFeeds(list);
      } catch (err) {
        setError(err instanceof ApiClientError ? err.message : "iCal bağlantıları yüklenemedi.");
      }
    }
  }

  async function handleAddFeed(e: React.FormEvent) {
    e.preventDefault();
    if (!editPropId || busy) return;
    setError(null);
    setBusy(true);
    try {
      const created = await apiRequest<IcalFeed>(`/api/proxy/properties/${editPropId}/ical-feeds`, {
        method: "POST",
        body: { name: feedName.trim(), feedUrl: feedUrl.trim() },
      });
      setFeeds((prev) => [...prev, created]);
      setFeedName("");
      setFeedUrl("");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Takvim bağlantısı eklenemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function handleSyncFeed(feedId: string) {
    if (!editPropId || busy) return;
    setError(null);
    setSyncMessage(null);
    setBusy(true);
    try {
      const res = await apiRequest<IcalSyncResult>(
        `/api/proxy/properties/${editPropId}/ical-feeds/${feedId}/sync`,
        { method: "POST" }
      );
      setFeeds((prev) => prev.map((f) => (f.id === feedId ? res.feed : f)));
      setSyncMessage(
        `${res.importedCount} tarih kapatıldı${res.skippedConflicts > 0 ? `, ${res.skippedConflicts} çakışma atlandı` : ""}.`
      );
      await onSaved("Takvim senkronlandı.");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Senkronizasyon başarısız.");
    } finally {
      setBusy(false);
    }
  }

  async function handleDeleteFeed(feedId: string) {
    if (!editPropId || busy) return;
    setBusy(true);
    try {
      await apiRequest(`/api/proxy/properties/${editPropId}/ical-feeds/${feedId}`, {
        method: "DELETE",
      });
      setFeeds((prev) => prev.filter((f) => f.id !== feedId));
      await onSaved("Takvim bağlantısı kaldırıldı.");
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Bağlantı silinemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function saveBusiness(e: React.FormEvent) {
    e.preventDefault();
    if (busy) return;
    setError(null);
    setBusy(true);
    try {
      const payload = {
        name: bizName.trim(),
        whatsappPhone: bizPhone.trim() || null,
        ibanInfo: bizIban.trim() || null,
        accountHolder: bizHolder.trim() || null,
      };
      if (editBizId) {
        await apiRequest(`/api/proxy/businesses/${editBizId}`, { method: "PATCH", body: payload });
        await onSaved("İşletme güncellendi.");
      } else {
        await apiRequest("/api/proxy/businesses", { method: "POST", body: payload });
        await onSaved("Yeni işletme eklendi.");
      }
      loadBusiness(null);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "İşletme kaydedilemedi.");
    } finally {
      setBusy(false);
    }
  }

  async function saveProperty(e: React.FormEvent) {
    e.preventDefault();
    if (busy) return;
    setError(null);
    setBusy(true);
    try {
      const targetBiz = propBizId || businesses[0]?.id;
      const trimmedWeekend = propWeekendRate.trim();
      const parsedWeekend = trimmedWeekend ? Number(trimmedWeekend) : null;
      if (editPropId) {
        await apiRequest(`/api/proxy/properties/${editPropId}`, {
          method: "PATCH",
          body: {
            businessId: targetBiz,
            name: propName.trim(),
            district: propDistrict.trim(),
            maxGuests: Number(propGuests),
            nightlyRateTry: Number(propRate),
            weekendRateTry: parsedWeekend,
            clearWeekendRate: !trimmedWeekend,
            active: propActive,
          },
        });
        await onSaved("Bungalov / villa güncellendi.");
      } else {
        await apiRequest("/api/proxy/properties", {
          method: "POST",
          body: {
            businessId: targetBiz,
            code: propCode.trim().toUpperCase(),
            name: propName.trim(),
            district: propDistrict.trim(),
            maxGuests: Number(propGuests),
            nightlyRateTry: Number(propRate),
            weekendRateTry: parsedWeekend,
          },
        });
        await onSaved("Yeni bungalov / villa eklendi.");
      }
      loadProperty(null);
    } catch (err) {
      setError(err instanceof ApiClientError ? err.message : "Villa kaydedilemedi.");
    } finally {
      setBusy(false);
    }
  }

  return (
    <BottomSheet open={open} title="İşletme ve Villa Yönetimi" onClose={onClose}>
      <div className="grid grid-cols-2 gap-1 rounded-md border border-[#d6d3d1] p-1 bg-[#f5f5f4] mb-4">
        <button
          type="button"
          onClick={() => {
            setTab("business");
            setError(null);
          }}
          className={`min-h-[44px] rounded-sm text-xs font-bold ${
            tab === "business" ? "bg-white text-[#14532d] border border-[#e7e5e4]" : "text-[#57534e]"
          }`}
        >
          İşletmeler
        </button>
        <button
          type="button"
          onClick={() => {
            setTab("property");
            setError(null);
          }}
          className={`min-h-[44px] rounded-sm text-xs font-bold ${
            tab === "property" ? "bg-white text-[#14532d] border border-[#e7e5e4]" : "text-[#57534e]"
          }`}
        >
          Bungalov / Villa
        </button>
      </div>

      {error && (
        <div role="alert" className="mb-3 rounded-md border border-red-300 bg-red-50 px-3 py-2 text-sm text-red-800">
          {error}
        </div>
      )}

      {tab === "business" ? (
        <div className="space-y-4">
          <form onSubmit={saveBusiness} className="space-y-2.5 border-b border-[#e7e5e4] pb-4">
            <div className="flex items-center justify-between">
              <h3 className="text-xs font-bold text-[#1c1917]">
                {editBizId ? "İşletmeyi Düzenle" : "Yeni İşletme Ekle"}
              </h3>
              {editBizId && (
                <button
                  type="button"
                  onClick={() => loadBusiness(null)}
                  className="text-xs text-[#14532d] font-semibold"
                >
                  Yeni ekle
                </button>
              )}
            </div>
            <input
              type="text"
              required
              placeholder="İşletme adı"
              value={bizName}
              onChange={(e) => setBizName(e.target.value)}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-[16px]"
            />
            <input
              type="tel"
              placeholder="WhatsApp telefonu"
              value={bizPhone}
              onChange={(e) => setBizPhone(formatTrPhoneInput(e.target.value))}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-[16px] font-mono"
            />
            <input
              type="text"
              placeholder="IBAN"
              value={bizIban}
              onChange={(e) => setBizIban(e.target.value.toUpperCase())}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-[16px] font-mono"
            />
            <input
              type="text"
              placeholder="Hesap sahibi"
              value={bizHolder}
              onChange={(e) => setBizHolder(e.target.value)}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-[16px]"
            />
            <button
              type="submit"
              disabled={busy}
              className="w-full min-h-[44px] rounded-md bg-[#14532d] text-white text-sm font-semibold disabled:opacity-60"
            >
              {busy ? "Kaydediliyor..." : editBizId ? "Değişiklikleri Kaydet" : "İşletme Ekle"}
            </button>
          </form>

          <ul className="space-y-2">
            {businesses.map((b) => (
              <li
                key={b.id}
                className="flex items-center justify-between gap-2 rounded-md border border-[#e7e5e4] px-3 py-2 text-xs"
              >
                <div className="min-w-0">
                  <div className="font-bold text-[#1c1917] truncate">{b.name}</div>
                  <div className="text-[#57534e] font-mono truncate">{b.ibanInfo || "IBAN girilmedi"}</div>
                </div>
                <button
                  type="button"
                  onClick={() => loadBusiness(b)}
                  className="min-h-[44px] px-3 rounded-md border border-[#d6d3d1] text-xs font-semibold shrink-0"
                >
                  Düzenle
                </button>
              </li>
            ))}
          </ul>
        </div>
      ) : (
        <div className="space-y-4">
          <form onSubmit={saveProperty} className="space-y-2.5 border-b border-[#e7e5e4] pb-4">
            <div className="flex items-center justify-between">
              <h3 className="text-xs font-bold text-[#1c1917]">
                {editPropId ? "Bungalov Düzenle" : "Yeni Bungalov / Villa Ekle"}
              </h3>
              {editPropId && (
                <button
                  type="button"
                  onClick={() => loadProperty(null)}
                  className="text-xs text-[#14532d] font-semibold"
                >
                  Yeni ekle
                </button>
              )}
            </div>

            <select
              required
              value={propBizId || businesses[0]?.id || ""}
              onChange={(e) => setPropBizId(e.target.value)}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2.5 text-[16px]"
            >
              {businesses.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.name}
                </option>
              ))}
            </select>

            <div className="grid grid-cols-3 gap-2">
              {!editPropId && (
                <input
                  type="text"
                  required
                  maxLength={32}
                  placeholder="Kod (BNG-3)"
                  value={propCode}
                  onChange={(e) => setPropCode(e.target.value)}
                  className="min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-[16px] uppercase font-mono"
                />
              )}
              <input
                type="text"
                required
                placeholder="Bungalov adı"
                value={propName}
                onChange={(e) => setPropName(e.target.value)}
                className={`${editPropId ? "col-span-3" : "col-span-2"} min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-[16px]`}
              />
            </div>

            <div className="grid grid-cols-3 gap-2">
              <input
                type="text"
                required
                placeholder="Bölge"
                value={propDistrict}
                onChange={(e) => setPropDistrict(e.target.value)}
                className="min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-[16px]"
              />
              <input
                type="number"
                required
                min="1"
                max="30"
                placeholder="Kişi"
                value={propGuests}
                onChange={(e) => setPropGuests(e.target.value)}
                className="min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-[16px] font-mono tabular-nums"
              />
              <input
                type="number"
                required
                min="100"
                step="50"
                placeholder="Gecelik ₺"
                value={propRate}
                onChange={(e) => setPropRate(e.target.value)}
                className="min-h-[44px] rounded-md border border-[#d6d3d1] px-2.5 text-[16px] font-mono tabular-nums"
              />
            </div>

            <div>
              <label htmlFor="mp-weekend" className="block text-[11px] font-semibold text-[#57534E] mb-1">
                Hafta Sonu (Cum–Cmt) ₺ — opsiyonel
              </label>
              <input
                id="mp-weekend"
                type="number"
                min="100"
                step="50"
                placeholder="Boş bırakılırsa normal gecelik fiyat kullanılır"
                value={propWeekendRate}
                onChange={(e) => setPropWeekendRate(e.target.value)}
                className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] px-3 text-[16px] font-mono tabular-nums"
              />
            </div>

            {editPropId && (
              <label className="flex items-center justify-between gap-2 rounded-md border border-[#e7e5e4] bg-[#fafaf9] px-3 py-2.5 text-xs font-semibold text-[#1c1917] cursor-pointer">
                <span>Durum: {propActive ? "Aktif (takvimde rezerve edilebilir)" : "Pasif (yeni rezervasyona kapalı)"}</span>
                <input
                  type="checkbox"
                  checked={propActive}
                  onChange={(e) => setPropActive(e.target.checked)}
                  className="w-4 h-4 accent-[#14532d]"
                />
              </label>
            )}

            <button
              type="submit"
              disabled={busy}
              className="w-full min-h-[44px] rounded-md bg-[#14532d] text-white text-sm font-semibold disabled:opacity-60"
            >
              {busy ? "Kaydediliyor..." : editPropId ? "Değişiklikleri Kaydet" : "Bungalov Ekle"}
            </button>
          </form>

          {editPropId && (
            <div className="space-y-2 border-b border-[#e7e5e4] pb-4">
              {/* Collapsible Special Date Price Overrides */}
              <div className="rounded-md border border-[#e7e5e4] bg-[#fafaf9]">
                <button
                  type="button"
                  onClick={() => void toggleOverridesPanel()}
                  className="w-full min-h-[42px] px-3 flex items-center justify-between text-xs font-bold text-[#1c1917] cursor-pointer"
                >
                  <span>Özel Tarih Fiyatları (Bayram, Yılbaşı)</span>
                  {overridesOpen ? <ChevronUp size={15} /> : <ChevronDown size={15} />}
                </button>
                {overridesOpen && (
                  <div className="px-3 pb-3 pt-2 border-t border-[#e7e5e4] space-y-2.5">
                    <form onSubmit={handleAddOverride} className="space-y-2">
                      <div className="grid grid-cols-2 gap-2">
                        <input
                          type="date"
                          required
                          value={ovStart}
                          onChange={(e) => setOvStart(e.target.value)}
                          className="min-h-[40px] rounded border border-[#d6d3d1] bg-white px-2 text-[16px]"
                        />
                        <input
                          type="date"
                          required
                          value={ovEnd}
                          onChange={(e) => setOvEnd(e.target.value)}
                          className="min-h-[40px] rounded border border-[#d6d3d1] bg-white px-2 text-[16px]"
                        />
                      </div>
                      <div className="grid grid-cols-2 gap-2">
                        <input
                          type="number"
                          required
                          min="1"
                          step="50"
                          placeholder="Gecelik ₺"
                          value={ovRate}
                          onChange={(e) => setOvRate(e.target.value)}
                          className="min-h-[40px] rounded border border-[#d6d3d1] bg-white px-2 text-[16px] tabular-nums"
                        />
                        <input
                          type="text"
                          maxLength={80}
                          placeholder="Etiket (ör. Yılbaşı)"
                          value={ovLabel}
                          onChange={(e) => setOvLabel(e.target.value)}
                          className="min-h-[40px] rounded border border-[#d6d3d1] bg-white px-2 text-[16px]"
                        />
                      </div>
                      <button
                        type="submit"
                        disabled={busy}
                        className="w-full min-h-[38px] rounded border border-[#14532d] bg-white text-xs font-bold text-[#14532d] cursor-pointer"
                      >
                        Özel Fiyat Ekle
                      </button>
                    </form>

                    {overrides.length > 0 && (
                      <ul className="space-y-1">
                        {overrides.map((o) => (
                          <li
                            key={o.id}
                            className="flex items-center justify-between gap-2 rounded border border-[#e7e5e4] bg-white px-2.5 py-1.5 text-[11px]"
                          >
                            <span className="truncate">
                              <strong>{o.label}</strong> ({o.startDate} → {o.endDate}) ·{" "}
                              <span className="font-mono tabular-nums">{formatTry(o.nightlyRateTry)}</span>
                            </span>
                            <button
                              type="button"
                              onClick={() => void handleDeleteOverride(o.id)}
                              aria-label="Özel fiyatı sil"
                              className="text-red-700 p-1 cursor-pointer"
                            >
                              <Trash2 size={13} />
                            </button>
                          </li>
                        ))}
                      </ul>
                    )}
                  </div>
                )}
              </div>

              {/* Collapsible Airbnb / Booking iCal Sync */}
              <div className="rounded-md border border-[#e7e5e4] bg-[#fafaf9]">
                <button
                  type="button"
                  onClick={() => void toggleIcalPanel()}
                  className="w-full min-h-[42px] px-3 flex items-center justify-between text-xs font-bold text-[#1c1917] cursor-pointer"
                >
                  <span>Airbnb / Booking Takvim (iCal)</span>
                  {icalOpen ? <ChevronUp size={15} /> : <ChevronDown size={15} />}
                </button>
                {icalOpen && (
                  <div className="px-3 pb-3 pt-2 border-t border-[#e7e5e4] space-y-2.5 text-xs">
                    {propIcalToken && (
                      <div className="space-y-1">
                        <div className="text-[11px] font-semibold text-[#57534E]">
                          Dışa aktarma linki (Airbnb/Booking&apos;e yapıştırın)
                        </div>
                        <button
                          type="button"
                          onClick={async () => {
                            const url = `${origin || window.location.origin}/api/v1/public/properties/${propIcalToken}/calendar.ics`;
                            try {
                              await navigator.clipboard.writeText(url);
                              setCopiedIcal(true);
                              setTimeout(() => setCopiedIcal(false), 2000);
                            } catch {
                              // ignore
                            }
                          }}
                          className="w-full min-h-[38px] px-2.5 rounded border border-[#d6d3d1] bg-white flex items-center justify-between gap-2 font-semibold text-[#14532d] cursor-pointer"
                        >
                          <span className="truncate font-mono text-[10px]">
                            /calendar.ics linki
                          </span>
                          <span className="inline-flex items-center gap-1 shrink-0">
                            {copiedIcal ? <Check size={13} /> : <Copy size={13} />}
                            {copiedIcal ? "Kopyalandı" : "Kopyala"}
                          </span>
                        </button>
                      </div>
                    )}

                    <form onSubmit={handleAddFeed} className="space-y-2">
                      <input
                        type="text"
                        required
                        maxLength={80}
                        placeholder="Platform adı (ör. Airbnb)"
                        value={feedName}
                        onChange={(e) => setFeedName(e.target.value)}
                        className="w-full min-h-[40px] rounded border border-[#d6d3d1] bg-white px-2.5 text-[16px]"
                      />
                      <input
                        type="url"
                        required
                        placeholder="https://.../calendar.ics"
                        value={feedUrl}
                        onChange={(e) => setFeedUrl(e.target.value)}
                        className="w-full min-h-[40px] rounded border border-[#d6d3d1] bg-white px-2.5 text-[16px] font-mono"
                      />
                      <button
                        type="submit"
                        disabled={busy}
                        className="w-full min-h-[38px] rounded border border-[#14532d] bg-white text-xs font-bold text-[#14532d] cursor-pointer"
                      >
                        Dış Takvim Bağla
                      </button>
                    </form>

                    {syncMessage && (
                      <div className="rounded border border-[#86EFAC] bg-[#DCFCE7]/60 px-2.5 py-1.5 text-[11px] font-semibold text-[#14532D]">
                        {syncMessage}
                      </div>
                    )}

                    {feeds.length > 0 && (
                      <ul className="space-y-1.5">
                        {feeds.map((f) => (
                          <li
                            key={f.id}
                            className="rounded border border-[#e7e5e4] bg-white px-2.5 py-2 space-y-1.5"
                          >
                            <div className="flex items-center justify-between gap-2">
                              <span className="font-bold text-[#1c1917] truncate">{f.name}</span>
                              <div className="flex items-center gap-1 shrink-0">
                                <button
                                  type="button"
                                  disabled={busy}
                                  onClick={() => void handleSyncFeed(f.id)}
                                  className="min-h-[30px] px-2 rounded border border-[#14532d] text-[10px] font-bold text-[#14532d] inline-flex items-center gap-1 cursor-pointer"
                                >
                                  <RefreshCw size={11} />
                                  <span>Şimdi Senkronla</span>
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  onClick={() => void handleDeleteFeed(f.id)}
                                  aria-label="Bağlantıyı sil"
                                  className="p-1 text-red-700 cursor-pointer"
                                >
                                  <Trash2 size={13} />
                                </button>
                              </div>
                            </div>
                            <div className="text-[10px] text-[#57534e] space-y-0.5">
                              <div>
                                {f.lastStatus === "ERROR"
                                  ? `Hata: ${f.lastError || "Erişilemedi"}`
                                  : f.lastStatus === "OK"
                                    ? `${f.importedCount} tarih içe aktarıldı`
                                    : "Henüz senkronlanmadı"}
                              </div>
                              {(f.skippedConflicts ?? 0) > 0 && (
                                <div className="text-[#92400e] font-semibold">
                                  Uyarı: {f.skippedConflicts} tarih mevcut rezervasyonla çakıştığı için atlandı.
                                </div>
                              )}
                            </div>
                          </li>
                        ))}
                      </ul>
                    )}
                  </div>
                )}
              </div>
            </div>
          )}

          <ul className="space-y-2">
            {properties.map((p) => (
              <li
                key={p.id}
                className="flex items-center justify-between gap-2 rounded-md border border-[#e7e5e4] px-3 py-2 text-xs"
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span className="font-bold text-[#1c1917] truncate">{p.name}</span>
                    {!p.active && (
                      <span className="rounded-full bg-[#f5f5f4] border border-[#d6d3d1] px-2 py-0.5 text-[10px] font-semibold text-[#57534e] shrink-0">
                        Pasif
                      </span>
                    )}
                  </div>
                  <div className="text-[#57534e] truncate">
                    {p.businessName} · {p.maxGuests} kişi ·{" "}
                    <span className="font-mono tabular-nums">{formatTry(p.nightlyRateTry)}</span>
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => loadProperty(p)}
                  className="min-h-[44px] px-3 rounded-md border border-[#d6d3d1] text-xs font-semibold shrink-0"
                >
                  Düzenle
                </button>
              </li>
            ))}
          </ul>
        </div>
      )}

      {onLogout && (
        <div className="lg:hidden mt-5 pt-4 border-t border-[#e7e5e4]">
          <button
            type="button"
            onClick={onLogout}
            className="w-full min-h-[44px] px-3 rounded-md border border-[#d6d3d1] bg-white hover:bg-[#f5f5f4] flex items-center justify-center gap-2 text-sm font-semibold text-[#44403c]"
          >
            <LogOut size={16} />
            <span>Çıkış Yap</span>
          </button>
        </div>
      )}
    </BottomSheet>
  );
}
