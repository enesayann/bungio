"use client";

import { useState } from "react";
import { Bookmark, Plus, RotateCcw, Search, X } from "lucide-react";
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

interface DesktopFilterBarProps {
  filters: CalendarFilters;
  totalProperties: number;
  visibleProperties: number;
  onChange: (next: CalendarFilters) => void;
}

export function DesktopFilterBar({
  filters,
  totalProperties,
  visibleProperties,
  onChange,
}: DesktopFilterBarProps) {
  const [customPresets, setCustomPresets] = useState<SavedFilterPreset[]>(() => readCustomPresets());
  const [saving, setSaving] = useState(false);
  const [presetName, setPresetName] = useState("");

  const hasActiveFilter = hasActiveFilters(filters);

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

  const allPresets = [...BUILTIN_PRESETS, ...customPresets];

  return (
    <div className="bg-white border border-[#e7e5e4] rounded-lg px-3 py-2 space-y-2">
      {/* Row 1: Search + Channel + Status */}
      <div className="flex flex-wrap items-center gap-2">
        <div className="relative flex-1 min-w-[140px]">
          <Search
            size={14}
            className="absolute left-2.5 top-1/2 -translate-y-1/2 text-[#78716c] pointer-events-none"
          />
          <input
            type="search"
            value={filters.query}
            onChange={(e) => onChange({ ...filters, query: e.target.value })}
            placeholder="Villa veya misafir ara..."
            aria-label="Villa veya misafir ara"
            className="w-full min-h-[40px] pl-8 pr-2.5 rounded-md border border-[#d6d3d1] bg-white text-xs text-[#1c1917] focus:outline-none focus:ring-2 focus:ring-[#14532d]"
          />
        </div>

        <select
          aria-label="Kanal filtresi"
          value={filters.channel}
          onChange={(e) => onChange({ ...filters, channel: e.target.value as "" | BookingChannel })}
          className="min-h-[40px] rounded-md border border-[#d6d3d1] bg-white px-2 text-xs font-medium text-[#1c1917]"
        >
          <option value="">Tüm Kanallar</option>
          <option value="WHATSAPP">WhatsApp</option>
          <option value="INSTAGRAM">Instagram</option>
          <option value="PHONE">Telefon</option>
          <option value="WEB">Web</option>
          <option value="AGENCY">Acente</option>
        </select>

        <select
          aria-label="Durum filtresi"
          value={filters.status}
          onChange={(e) =>
            onChange({
              ...filters,
              status: e.target.value as "" | ReservationStatus,
              onlyPendingHold: e.target.value === "HOLD" ? filters.onlyPendingHold : false,
            })
          }
          className="min-h-[40px] rounded-md border border-[#d6d3d1] bg-white px-2 text-xs font-medium text-[#1c1917]"
        >
          <option value="">Tüm Durumlar</option>
          <option value="HOLD">Ön Rez. (HOLD)</option>
          <option value="CONFIRMED">Kısmi Ödeme</option>
          <option value="PAID_IN_FULL">Tam Ödendi</option>
        </select>

        <button
          type="button"
          onClick={() => onChange({ ...filters, minGuests: filters.minGuests >= 4 ? 0 : 4 })}
          className={`min-h-[40px] px-2.5 rounded-md border text-xs font-semibold ${
            filters.minGuests >= 4
              ? "bg-[#14532d] border-[#14532d] text-white"
              : "bg-white border-[#d6d3d1] text-[#44403c] hover:bg-[#f5f5f4]"
          }`}
        >
          4+ kişi
        </button>

        {hasActiveFilter && (
          <button
            type="button"
            onClick={() => onChange(EMPTY_FILTERS)}
            className="min-h-[40px] px-2.5 rounded-md border border-[#d6d3d1] bg-[#f5f5f4] text-xs font-semibold text-[#1c1917] inline-flex items-center gap-1"
          >
            <RotateCcw size={13} />
            <span>Temizle</span>
          </button>
        )}
      </div>

      {/* Row 2: Saved presets */}
      <div className="flex flex-wrap items-center gap-1.5 pt-1 border-t border-[#f0eeeb]">
        <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-[#78716c] mr-1">
          <Bookmark size={12} />
          Kayıtlı:
        </span>

        {allPresets.map((preset) => (
          <span
            key={preset.id}
            className={`inline-flex items-center rounded-full border text-[11px] font-semibold ${
              preset.builtIn
                ? "border-[#e7e5e4] bg-[#fafaf9] text-[#44403c]"
                : "border-amber-300 bg-amber-50 text-amber-900"
            }`}
          >
            <button
              type="button"
              onClick={() => onChange({ ...preset.filters })}
              className="px-2.5 py-1 hover:underline"
            >
              {preset.name}
            </button>
            {!preset.builtIn && (
              <button
                type="button"
                aria-label={`${preset.name} filtresini sil`}
                onClick={() => handleRemovePreset(preset.id)}
                className="pr-2 py-1 text-amber-700 hover:text-amber-950"
              >
                <X size={11} />
              </button>
            )}
          </span>
        ))}

        {hasActiveFilter && !saving && (
          <button
            type="button"
            onClick={() => setSaving(true)}
            className="inline-flex items-center gap-1 px-2.5 py-1 rounded-full border border-dashed border-[#14532d] text-[#14532d] text-[11px] font-semibold hover:bg-[#f0fdf4]"
          >
            <Plus size={11} />
            <span>Filtreyi kaydet</span>
          </button>
        )}

        {saving && (
          <form onSubmit={handleSavePreset} className="inline-flex items-center gap-1">
            <input
              type="text"
              autoFocus
              maxLength={28}
              value={presetName}
              onChange={(e) => setPresetName(e.target.value)}
              placeholder="Filtre adı..."
              className="h-7 px-2 rounded-md border border-[#d6d3d1] text-[11px] w-28"
            />
            <button
              type="submit"
              className="h-7 px-2 rounded-md bg-[#14532d] text-white text-[11px] font-semibold"
            >
              Kaydet
            </button>
            <button
              type="button"
              onClick={() => setSaving(false)}
              className="h-7 px-1.5 text-[#57534e]"
              aria-label="Vazgeç"
            >
              <X size={13} />
            </button>
          </form>
        )}

        <span className="ml-auto text-[11px] text-[#78716c] font-mono tabular-nums">
          {visibleProperties} / {totalProperties} tesis
        </span>
      </div>
    </div>
  );
}
