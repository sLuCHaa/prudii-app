import { useEffect, useState } from "react";
import { useAppStore } from "../../stores/appStore";
import { autoOccasion, resolveSeason } from "../../lib/seasons/calendar";
import type { Intensity, OccasionId, SeasonId } from "../../lib/seasons/types";
import type { AppSettings } from "../../types";

export interface SeasonState {
  enabled: boolean;
  season: SeasonId;
  occasion: OccasionId;
  dark: boolean;
  reducedMotion: boolean;
  intensity: Intensity;
  pointer: boolean;
  settings: AppSettings;
}

const HOUR = 3_600_000;
const QUERY = "(prefers-reduced-motion: reduce)";

function useReducedMotionQuery(): boolean {
  const [reduced, setReduced] = useState(() => window.matchMedia?.(QUERY).matches ?? false);
  useEffect(() => {
    const mq = window.matchMedia?.(QUERY);
    if (!mq) return;
    const on = () => setReduced(mq.matches);
    mq.addEventListener("change", on);
    on();
    return () => mq.removeEventListener("change", on);
  }, []);
  return reduced;
}

export function useSeasonState(): SeasonState {
  const settings = useAppStore((s) => s.appSettings);
  const dark = useAppStore((s) => s.darkMode);
  const reducedMotion = useReducedMotionQuery();
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const id = window.setInterval(() => setNow(new Date()), HOUR);
    return () => window.clearInterval(id);
  }, []);

  return {
    enabled: settings.seasons_enabled,
    season: resolveSeason(settings.seasons_mode, now),
    occasion: settings.seasons_occasions ? autoOccasion(now) : "none",
    dark,
    reducedMotion,
    intensity: settings.seasons_intensity,
    pointer: settings.seasons_pointer,
    settings,
  };
}
