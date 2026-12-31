import type { OccasionId, SeasonId, SeasonMode } from "./types";

export function easterSunday(year: number): Date {
  const a = year % 19;
  const b = Math.floor(year / 100);
  const c = year % 100;
  const d = Math.floor(b / 4);
  const e = b % 4;
  const f = Math.floor((b + 8) / 25);
  const g = Math.floor((b - f + 1) / 3);
  const h = (19 * a + b - d - g + 15) % 30;
  const i = Math.floor(c / 4);
  const k = c % 4;
  const l = (32 + 2 * e + 2 * i - h - k) % 7;
  const m = Math.floor((a + 11 * h + 22 * l) / 451);
  const month = Math.floor((h + l - 7 * m + 114) / 31);
  const day = ((h + l - 7 * m + 114) % 31) + 1;
  return new Date(year, month - 1, day);
}

export function autoSeason(d: Date): SeasonId {
  const m = d.getMonth();
  if (m >= 2 && m <= 4) return "spring";
  if (m >= 5 && m <= 7) return "summer";
  if (m >= 8 && m <= 10) return "autumn";
  return "winter";
}

export function autoOccasion(d: Date): OccasionId {
  const m = d.getMonth();
  const day = d.getDate();
  if ((m === 11 && day === 31) || (m === 0 && day === 1)) return "newyear";
  if (m === 9 && day >= 24) return "halloween";
  const day0 = new Date(d.getFullYear(), m, day);
  const easter = easterSunday(d.getFullYear());
  const diff = Math.round((day0.getTime() - easter.getTime()) / 86400000);
  if (diff >= -2 && diff <= 1) return "easter";
  return "none";
}

export function resolveSeason(mode: SeasonMode, d: Date): SeasonId {
  return mode === "auto" ? autoSeason(d) : mode;
}

export function fireworksWindow(d: Date): boolean {
  const m = d.getMonth();
  const day = d.getDate();
  if (m === 11 && day === 31) return d.getHours() >= 18;
  return m === 0 && day === 1 && d.getHours() < 12;
}
