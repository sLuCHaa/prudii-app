import type { AppSettings } from "../../types";
import { createBubbles } from "./effects/bubbles";
import { createButterfly } from "./effects/butterfly";
import { createFireworks } from "./effects/fireworks";
import { createFireflies } from "./effects/fireflies";
import { createLeaves } from "./effects/leaves";
import { createPlane } from "./effects/plane";
import { createShootingStar } from "./effects/shootingStar";
import { createSnow } from "./effects/snow";
import { createSpider } from "./effects/spider";
import type { Effect, EffectId, OccasionId, SeasonId } from "./types";

export const EFFECT_FACTORIES: Partial<Record<EffectId, () => Effect>> = {
  snow: createSnow,
  leaves: () => createLeaves("leaf"),
  petals: () => createLeaves("petal"),
  butterfly: createButterfly,
  bubbles: createBubbles,
  fireflies: createFireflies,
  shootingStar: createShootingStar,
  plane: createPlane,
  spider: createSpider,
  fireworks: createFireworks,
};
export const availableEffects = (): EffectId[] => Object.keys(EFFECT_FACTORIES) as EffectId[];

const BY_SEASON: Record<SeasonId, { id: EffectId; darkOnly?: boolean; lightOnly?: boolean; needsPointer?: boolean }[]> = {
  winter: [{ id: "snow" }],
  autumn: [{ id: "leaves" }],
  spring: [{ id: "petals" }, { id: "butterfly", needsPointer: true }],
  summer: [
    { id: "bubbles", lightOnly: true },
    { id: "fireflies", darkOnly: true },
    { id: "shootingStar", darkOnly: true },
  ],
};

export function activeEffects(i: {
  season: SeasonId;
  occasion: OccasionId;
  dark: boolean;
  settings: Pick<AppSettings, "seasons_enabled" | "seasons_pointer" | "seasons_send_plane">;
  available: EffectId[];
}): EffectId[] {
  if (!i.settings.seasons_enabled) return [];
  const out: EffectId[] = [];
  for (const e of BY_SEASON[i.season]) {
    if (e.darkOnly && !i.dark) continue;
    if (e.lightOnly && i.dark) continue;
    if (e.needsPointer && !i.settings.seasons_pointer) continue;
    out.push(e.id);
  }
  if (i.settings.seasons_send_plane) out.push("plane");
  if (i.occasion === "halloween") out.push("spider");
  if (i.occasion === "newyear") out.push("fireworks");
  return out.filter((id) => i.available.includes(id));
}
