"use client";

import { useState } from "react";
import { Bookmark, Plus, RotateCcw, Search, X } from "lucide-react";
import { BottomSheet } from "@/components/BottomSheet";
import {
  BUILTIN_PRESETS,
  EMPTY_FILTERS,
  hasActiveFilters,
  readCustomPresets,
  writeCustomPresets,
  type CalendarFilters,
  type SavedFilterPreset,
} from "@/lib/filters";
import type { BookingChannel, ReservationStatus } from "@/lib/types";

interface MobileFilterSheetProps {
  open: boolean;
  filters: CalendarFilters;
  dayCount: 14 | 30;
  totalProperties: number;
  visibleProperties: number;
  onChangeFilters: (next: CalendarFilters) => void;
  onChangeDayCount: (days: 14 | 30) => void;
  onClose: () => void;
}

export function MobileFilterSheet({
  open,
  filters,
  dayCount,
  totalProperties,
  visibleProperties,
  onChangeFilters,
  onChangeDayCount,
  onClose,
}: MobileFilterSheetProps) {
  const [customPresets, setCustomPresets] = useState<SavedFilterPreset[]>(() => readCustomPresets());
  const [saving, setSaving] = useState(false);
  const [presetName, setPresetName] = useState("");

  const hasActiveFilter = hasActiveFilters(filters);
  const allPresets = [...BUILTIN_PRESETS, ...customPresets];

  function persistPresets(next: SavedFilterPreset[]) {
    setCustomPresets(next);
    writeCustomPresets(next);
  }

  function handleSavePreset(e: React.FormEvent) {
    e.preventDefault();
    const clean = presetName.trim();
    if (!clean) return;
    const item: SavedFilterPreset = {
      id: `custom-${Date.now()}`,
      name: clean,
      filters: { ...filters },
    };
    persistPresets([...customPresets, item]);
    setPresetName("");
    setSaving(false);
  }

  function handleRemovePreset(id: string) {
    persistPresets(customPresets.filter((p) => p.id !== id));
  }

  return (
    <BottomSheet open={open} title="Filtreler" onClose={onClose}>
      <div className="space-y-4">
        {/* Search */}
        <div>
          <label htmlFor="m-filter-query" className="block text-xs font-semibold text-[#1c1917] mb-1">
            Villa veya misafir ara
          </label>
          <div className="relative">
            <Search
              size={15}
              className="absolute left-3 top-1/2 -translate-y-1/2 text-[#78716c] pointer-events-none"
            />
            <input
              id="m-filter-query"
              type="search"
              value={filters.query}
              onChange={(e) => onChangeFilters({ ...filters, query: e.target.value })}
              placeholder="Örn: Bungalov 1, Ayşe..."
              className="w-full min-h-[44px] pl-9 pr-3 rounded-md border border-[#d6d3d1] bg-white text-sm text-[#1c1917] focus:outline-none focus:ring-2 focus:ring-[#14532d]"
            />
          </div>
        </div>

        {/* Date window: 14g / 30g */}
        <div>
          <div className="text-xs font-semibold text-[#1c1917] mb-1">Görünüm aralığı</div>
          <div className="grid grid-cols-2 rounded-md border border-[#d6d3d1] overflow-hidden">
            <button
              type="button"
              onClick={() => onChangeDayCount(14)}
              className={`min-h-[42px] text-xs font-semibold ${
                dayCount === 14 ? "bg-[#1c1917] text-white" : "bg-white text-[#44403c]"
              }`}
            >
              14 gün
            </button>
            <button
              type="button"
              onClick={() => onChangeDayCount(30)}
              className={`min-h-[42px] text-xs font-semibold border-l border-[#d6d3d1] ${
                dayCount === 30 ? "bg-[#1c1917] text-white" : "bg-white text-[#44403c]"
              }`}
            >
              30 gün
            </button>
          </div>
        </div>

        {/* Channel + Status */}
        <div className="grid grid-cols-2 gap-2">
          <div>
            <label htmlFor="m-filter-channel" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Kanal
            </label>
            <select
              id="m-filter-channel"
              value={filters.channel}
              onChange={(e) => onChangeFilters({ ...filters, channel: e.target.value as "" | BookingChannel })}
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2 text-sm text-[#1c1917]"
            >
              <option value="">Tümü</option>
              <option value="WHATSAPP">WhatsApp</option>
              <option value="INSTAGRAM">Instagram</option>
              <option value="PHONE">Telefon</option>
              <option value="WEB">Web</option>
              <option value="AGENCY">Acente</option>
            </select>
          </div>

          <div>
            <label htmlFor="m-filter-status" className="block text-xs font-semibold text-[#1c1917] mb-1">
              Durum
            </label>
            <select
              id="m-filter-status"
              value={filters.status}
              onChange={(e) =>
                onChangeFilters({
                  ...filters,
                  status: e.target.value as "" | ReservationStatus,
                  onlyPendingHold: e.target.value === "HOLD" ? filters.onlyPendingHold : false,
                })
              }
              className="w-full min-h-[44px] rounded-md border border-[#d6d3d1] bg-white px-2 text-sm text-[#1c1917]"
            >
              <option value="">Tümü</option>
              <option value="HOLD">HOLD</option>
              <option value="CONFIRMED">Kısmi Ödeme</option>
              <option value="PAID_IN_FULL">Tam Ödendi</option>
            </select>
          </div>
        </div>

        {/* Capacity toggle */}
        <button
          type="button"
          onClick={() => onChangeFilters({ ...filters, minGuests: filters.minGuests >= 4 ? 0 : 4 })}
          className={`w-full min-h-[44px] px-3 rounded-md border text-xs font-semibold text-left flex items-center justify-between ${
            filters.minGuests >= 4
              ? "bg-[#14532d] border-[#14532d] text-white"
              : "bg-white border-[#d6d3d1] text-[#1c1917]"
          }`}
        >
          <span>Sadece 4+ kişilik tesisler</span>
          <span>{filters.minGuests >= 4 ? "Açık" : "Kapalı"}</span>
        </button>

        {/* Saved presets */}
        <div className="pt-2 border-t border-[#e7e5e4] space-y-2">
          <div className="flex items-center justify-between">
            <span className="inline-flex items-center gap-1 text-xs font-semibold text-[#57534e]">
              <Bookmark size={13} />
              Kayıtlı filtreler
            </span>
            <span className="text-[11px] text-[#78716c] font-mono tabular-nums">
              {visibleProperties} / {totalProperties} tesis
            </span>
          </div>

          <div className="flex flex-wrap gap-1.5">
            {allPresets.map((preset) => (
              <span
                key={preset.id}
                className={`inline-flex items-center rounded-full border text-xs font-semibold ${
                  preset.builtIn
                    ? "border-[#e7e5e4] bg-[#fafaf9] text-[#44403c]"
                    : "border-amber-300 bg-amber-50 text-amber-900"
                }`}
              >
                <button
                  type="button"
                  onClick={() => onChangeFilters({ ...preset.filters })}
                  className="px-3 py-1.5"
                >
                  {preset.name}
                </button>
                {!preset.builtIn && (
                  <button
                    type="button"
                    aria-label={`${preset.name} filtresini sil`}
                    onClick={() => handleRemovePreset(preset.id)}
                    className="pr-2.5 py-1.5 text-amber-700"
                  >
                    <X size={12} />
                  </button>
                )}
              </span>
            ))}

            {hasActiveFilter && !saving && (
              <button
                type="button"
                onClick={() => setSaving(true)}
                className="inline-flex items-center gap-1 px-3 py-1.5 rounded-full border border-dashed border-[#14532d] text-[#14532d] text-xs font-semibold"
              >
                <Plus size={12} />
                <span>Filtreyi kaydet</span>
              </button>
            )}
          </div>

          {saving && (
            <form onSubmit={handleSavePreset} className="flex items-center gap-2">
              <input
                type="text"
                autoFocus
                maxLength={28}
                value={presetName}
                onChange={(e) => setPresetName(e.target.value)}
                placeholder="Filtre adı..."
                className="flex-1 min-h-[40px] px-2.5 rounded-md border border-[#d6d3d1] text-sm"
              />
              <button
                type="submit"
                className="min-h-[40px] px-3 rounded-md bg-[#14532d] text-white text-xs font-semibold"
              >
                Kaydet
              </button>
              <button
                type="button"
                onClick={() => setSaving(false)}
                className="min-h-[40px] px-2 text-[#57534e]"
                aria-label="Vazgeç"
              >
                <X size={16} />
              </button>
            </form>
          )}
        </div>

        {/* Footer buttons */}
        <div className="grid grid-cols-2 gap-2 pt-2 border-t border-[#e7e5e4]">
          <button
            type="button"
            disabled={!hasActiveFilter}
            onClick={() => onChangeFilters(EMPTY_FILTERS)}
            className="min-h-[46px] rounded-md border border-[#d6d3d1] bg-white disabled:opacity-40 text-sm font-semibold text-[#1c1917] inline-flex items-center justify-center gap-1.5"
          >
            <RotateCcw size={14} />
            <span>Temizle</span>
          </button>
          <button
            type="button"
            onClick={onClose}
            className="min-h-[46px] rounded-md bg-[#14532d] text-white text-sm font-semibold"
          >
            Uygula ({visibleProperties} tesis)
          </button>
        </div>
      </div>
    </BottomSheet>
  );
}
