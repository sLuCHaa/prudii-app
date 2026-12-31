import type { Intensity } from "./types";

export const FACTOR: Record<Intensity, number> = { subtle: 0.45, normal: 1, lots: 2 };
export const MAX_DPR = 1.5;
export const CALM_ALPHA = 0.3;
export const MAX_DT = 3;

export function budget(base: number, i: Intensity): number {
  return Math.round(base * FACTOR[i]);
}
