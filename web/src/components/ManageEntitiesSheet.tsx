"use client";

import { useState } from "react";
import { LogOut } from "lucide-react";
import { BottomSheet } from "@/components/BottomSheet";
import { ApiClientError, apiRequest } from "@/lib/api";
import { formatTry } from "@/lib/format";
import { formatTrPhoneInput } from "@/lib/whatsapp";
import type { Business, Property } from "@/lib/types";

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
  const [propActive, setPropActive] = useState(true);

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
    if (!p) {
      setEditPropId("");
      setPropBizId(businesses[0]?.id ?? "");
      setPropCode("");
      setPropName("");
      setPropDistrict("Sapanca");
      setPropGuests("4");
      setPropRate("9500");
      setPropActive(true);
      return;
    }
    setEditPropId(p.id);
    setPropBizId(p.businessId);
    setPropCode(p.code);
    setPropName(p.name);
    setPropDistrict(p.district);
    setPropGuests(String(p.maxGuests));
    setPropRate(String(p.nightlyRateTry));
    setPropActive(p.active);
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
      if (editPropId) {
        await apiRequest(`/api/proxy/properties/${editPropId}`, {
          method: "PATCH",
          body: {
            businessId: targetBiz,
            name: propName.trim(),
            district: propDistrict.trim(),
            maxGuests: Number(propGuests),
            nightlyRateTry: Number(propRate),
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
