import type { ComponentType } from "react";
import type { OccasionId, SeasonId } from "../../lib/seasons/types";
import { AutumnSpace } from "./objects/AutumnSpace";
import { EasterEgg } from "./objects/EasterEgg";
import { BlossomPot } from "./objects/BlossomPot";
import { FireflyJar } from "./objects/FireflyJar";
import { SnowGlobe } from "./objects/SnowGlobe";
import { useSeasonState } from "./useSeasonState";

export const SLOT_OBJECTS: Partial<Record<SeasonId, ComponentType>> = { winter: SnowGlobe, autumn: AutumnSpace, spring: BlossomPot, summer: FireflyJar };
export const SLOT_EXTRAS: Partial<Record<OccasionId, ComponentType>> = { easter: EasterEgg };

export function SeasonSlot() {
  const { enabled, season, occasion, settings } = useSeasonState();
  if (!enabled || !settings.seasons_sidebar_object) return null;
  const Obj = SLOT_OBJECTS[season];
  const Extra = SLOT_EXTRAS[occasion];
  if (!Obj && !Extra) return null;
  return (
    <div data-season-slot="" className="relative h-[82px] shrink-0">
      {Obj && <Obj />}
      {Extra && <Extra />}
    </div>
  );
}
