import type { Palette } from "./types";

export const LEAF_COLORS = ["#D9772B", "#C2492F", "#E3B23C", "#9A5B2A", "#E08A3A"];
export const PETAL_COLORS = ["#F4AFC4", "#F8CBD8", "#EE96B0", "#FFE1EA"];
export const FIREWORK_COLORS = ["#FFD166", "#EF476F", "#7BDFF2", "#B2F7B8", "#F4A6FF", "#FFFFFF"];

export function paletteFor(dark: boolean): Palette {
  return {
    dark,
    flake: dark ? "#E8EEF6" : "#AFC1DA",
    cap: dark ? "#EEF2F8" : "#FFFFFF",
    capStroke: dark ? "rgba(160,180,210,.5)" : "#B3C3DA",
    leaves: LEAF_COLORS,
    petals: PETAL_COLORS,
    fireworks: FIREWORK_COLORS,
  };
}
