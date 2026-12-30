import type { BookingChannel, ReservationStatus } from "@/lib/types";

export interface CalendarFilters {
  query: string;
  channel: "" | BookingChannel;
  status: "" | ReservationStatus;
  onlyWithGap: boolean;
  onlyPendingHold: boolean;
  minGuests: number;
}

export const EMPTY_FILTERS: CalendarFilters = {
  query: "",
  channel: "",
  status: "",
  onlyWithGap: false,
  onlyPendingHold: false,
  minGuests: 0,
};

export interface SavedFilterPreset {
  id: string;
  name: string;
  filters: CalendarFilters;
  builtIn?: boolean;
}

export const STORAGE_KEY = "villagov_saved_filters";

export const BUILTIN_PRESETS: SavedFilterPreset[] = [
  {
    id: "builtin-gap",
    name: "Boşluğu olanlar",
    builtIn: true,
    filters: { ...EMPTY_FILTERS, onlyWithGap: true },
  },
  {
    id: "builtin-hold",
    name: "Kapora bekleyenler",
    builtIn: true,
    filters: { ...EMPTY_FILTERS, onlyPendingHold: true, status: "HOLD" },
  },
];

export function readCustomPresets(): SavedFilterPreset[] {
  if (typeof window === "undefined") return [];
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw) as SavedFilterPreset[];
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export function writeCustomPresets(presets: SavedFilterPreset[]): void {
  if (typeof window === "undefined") return;
  try {
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(presets));
  } catch {
    // Ignore storage quota errors
  }
}

export function countActiveFilters(filters: CalendarFilters): number {
  let count = 0;
  if (filters.query.trim()) count += 1;
  if (filters.channel) count += 1;
  if (filters.status || filters.onlyPendingHold) count += 1;
  if (filters.onlyWithGap) count += 1;
  if (filters.minGuests > 0) count += 1;
  return count;
}

export function hasActiveFilters(filters: CalendarFilters): boolean {
  return countActiveFilters(filters) > 0;
}
