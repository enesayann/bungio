import { format, parseISO, subDays } from "date-fns";
import { tr } from "date-fns/locale";

const ISTANBUL_TZ = "Europe/Istanbul";

const MONTHS_SHORT_TR = ["Oca", "Şub", "Mar", "Nis", "May", "Haz", "Tem", "Ağu", "Eyl", "Eki", "Kas", "Ara"];
const MONTHS_FULL_TR = [
  "Ocak",
  "Şubat",
  "Mart",
  "Nisan",
  "Mayıs",
  "Haziran",
  "Temmuz",
  "Ağustos",
  "Eylül",
  "Ekim",
  "Kasım",
  "Aralık",
];
const WEEKDAYS_SHORT_TR = ["Paz", "Pzt", "Sal", "Çar", "Per", "Cum", "Cmt"];

/**
 * Returns today's calendar date in Europe/Istanbul as YYYY-MM-DD.
 * Never derives dates via Date.prototype.toISOString() (which shifts days by UTC offset).
 */
export function todayIstanbul(): string {
  const parts = new Intl.DateTimeFormat("en-GB", {
    timeZone: ISTANBUL_TZ,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).formatToParts(new Date());

  const year = parts.find((p) => p.type === "year")?.value ?? "2026";
  const month = parts.find((p) => p.type === "month")?.value ?? "01";
  const day = parts.find((p) => p.type === "day")?.value ?? "01";
  return `${year}-${month}-${day}`;
}

export function parseYmd(ymd: string): { year: number; month: number; day: number } {
  const [y, m, d] = ymd.split("-").map(Number);
  return { year: y, month: m, day: d };
}

export function ymdToDate(ymd: string): Date {
  return parseISO(`${ymd}T12:00:00`);
}

export function dateToYmd(date: Date): string {
  return format(date, "yyyy-MM-dd");
}

function formatUtcDate(date: Date): string {
  const y = date.getUTCFullYear();
  const m = String(date.getUTCMonth() + 1).padStart(2, "0");
  const d = String(date.getUTCDate()).padStart(2, "0");
  return `${y}-${m}-${d}`;
}

export function addDays(ymd: string, delta: number): string {
  const { year, month, day } = parseYmd(ymd);
  const dt = new Date(Date.UTC(year, month - 1, day + delta));
  return formatUtcDate(dt);
}

export function diffDays(fromYmd: string, toYmd: string): number {
  const a = parseYmd(fromYmd);
  const b = parseYmd(toYmd);
  const msA = Date.UTC(a.year, a.month - 1, a.day);
  const msB = Date.UTC(b.year, b.month - 1, b.day);
  return Math.round((msB - msA) / 86_400_000);
}

export function dateSequence(fromYmd: string, count: number): string[] {
  const out: string[] = [];
  for (let i = 0; i < count; i++) {
    out.push(addDays(fromYmd, i));
  }
  return out;
}

export function weekdayIndex(ymd: string): number {
  const { year, month, day } = parseYmd(ymd);
  return new Date(Date.UTC(year, month - 1, day)).getUTCDay();
}

export function formatDayHeaderTr(ymd: string): { weekday: string; day: string; month: string } {
  const { month, day } = parseYmd(ymd);
  return {
    weekday: WEEKDAYS_SHORT_TR[weekdayIndex(ymd)],
    day: String(day),
    month: MONTHS_SHORT_TR[month - 1],
  };
}

export function formatShortDateTr(ymd: string): string {
  const { month, day } = parseYmd(ymd);
  return `${day} ${MONTHS_SHORT_TR[month - 1]}`;
}

export function formatTrShortDate(ymd: string): string {
  return format(ymdToDate(ymd), "d MMM", { locale: tr });
}

export function formatTrFullDate(ymd: string): string {
  return format(ymdToDate(ymd), "d MMMM yyyy, EEE", { locale: tr });
}

export function formatTrRange(checkIn: string, checkOut: string): string {
  return `${format(ymdToDate(checkIn), "d MMM", { locale: tr })} – ${format(ymdToDate(checkOut), "d MMM yyyy", { locale: tr })}`;
}

export function getCancelDeadlineDate(checkIn: string): string {
  return format(subDays(ymdToDate(checkIn), 7), "d MMMM yyyy", { locale: tr });
}

export function formatIstanbulTime(isoInstant: string | null): string {
  if (!isoInstant) return "";
  return new Intl.DateTimeFormat("tr-TR", {
    timeZone: ISTANBUL_TZ,
    hour: "2-digit",
    minute: "2-digit",
  }).format(new Date(isoInstant));
}

export function formatDateRangeTr(checkIn: string, checkOut: string): string {
  return `${formatShortDateTr(checkIn)} – ${formatShortDateTr(checkOut)}`;
}

export function formatMonthTitleTr(year: number, month: number): string {
  return `${MONTHS_FULL_TR[month - 1]} ${year}`;
}

export function monthStartYmd(year: number, month: number): string {
  return `${year}-${String(month).padStart(2, "0")}-01`;
}

export function monthEndExclusiveYmd(year: number, month: number): string {
  const dt = new Date(Date.UTC(year, month, 1));
  return formatUtcDate(dt);
}

export function addMonths(year: number, month: number, delta: number): { year: number; month: number } {
  const dt = new Date(Date.UTC(year, month - 1 + delta, 1));
  return { year: dt.getUTCFullYear(), month: dt.getUTCMonth() + 1 };
}

export function getMonthGrid(year: number, month: number): Array<string | null> {
  const first = monthStartYmd(year, month);
  const nextMonthFirst = monthEndExclusiveYmd(year, month);
  const daysInMonth = diffDays(first, nextMonthFirst);

  const startOffset = (weekdayIndex(first) + 6) % 7;
  const cells: Array<string | null> = [];
  for (let i = 0; i < startOffset; i++) {
    cells.push(null);
  }
  for (let d = 0; d < daysInMonth; d++) {
    cells.push(addDays(first, d));
  }
  while (cells.length % 7 !== 0) {
    cells.push(null);
  }
  return cells;
}

export function formatWeekdayShortTr(ymd: string): string {
  return WEEKDAYS_SHORT_TR[weekdayIndex(ymd)];
}

export function isWeekend(ymd: string): boolean {
  const wd = weekdayIndex(ymd);
  return wd === 0 || wd === 6;
}

export function getMonthOptions(
  centerYear: number,
  centerMonth: number
): Array<{ year: number; month: number; value: string; label: string }> {
  const list: Array<{ year: number; month: number; value: string; label: string }> = [];
  for (let delta = -3; delta <= 12; delta++) {
    const { year, month } = addMonths(centerYear, centerMonth, delta);
    list.push({
      year,
      month,
      value: `${year}-${String(month).padStart(2, "0")}`,
      label: formatMonthTitleTr(year, month),
    });
  }
  return list;
}

export function formatMonthShortYearTr(ymd: string): string {
  const { year, month } = parseYmd(ymd);
  return `${MONTHS_FULL_TR[month - 1]} ${year}`;
}

/**
 * Returns upcoming weekend range relative to todayYmd (Europe/Istanbul).
 * - Mon–Fri: upcoming Fri -> Sun (2 nights)
 * - Saturday: Sat -> Sun (1 night, tonight)
 * - Sunday: next Fri -> Sun (2 nights)
 */
export function getUpcomingWeekend(todayYmd: string): { checkIn: string; checkOut: string } {
  const wd = weekdayIndex(todayYmd); // 0=Sun .. 5=Fri, 6=Sat
  if (wd === 6) {
    return { checkIn: todayYmd, checkOut: addDays(todayYmd, 1) };
  }
  const daysToFriday = (5 - wd + 7) % 7;
  const checkIn = addDays(todayYmd, daysToFriday);
  return { checkIn, checkOut: addDays(checkIn, 2) };
}

export function getNextWeekend(todayYmd: string): { checkIn: string; checkOut: string } {
  const wd = weekdayIndex(todayYmd);
  if (wd === 6) {
    const nextFri = addDays(todayYmd, 6);
    return { checkIn: nextFri, checkOut: addDays(nextFri, 2) };
  }
  const first = getUpcomingWeekend(todayYmd);
  const checkIn = addDays(first.checkIn, 7);
  return { checkIn, checkOut: addDays(checkIn, 2) };
}
