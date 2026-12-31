import { describe, expect, it } from "vitest";
import { activeEffects } from "./registry";

const on = { seasons_enabled: true, seasons_pointer: true, seasons_send_plane: true };
const base = { occasion: "none" as const, dark: false, settings: on };

describe("activeEffects", () => {
  it("returns nothing when disabled", () => {
    expect(activeEffects({ ...base, season: "winter", settings: { ...on, seasons_enabled: false }, available: ["snow"] })).toEqual([]);
  });
  it("returns nothing when no effect is available", () => {
    expect(activeEffects({ ...base, season: "winter", available: [] })).toEqual([]);
  });
  it("returns snow in winter", () => {
    expect(activeEffects({ ...base, season: "winter", available: ["snow"] })).toEqual(["snow"]);
  });
  it("keeps fireflies for the dark theme only", () => {
    const available = ["bubbles", "fireflies"] as const;
    expect(activeEffects({ ...base, season: "summer", available: [...available] })).toEqual(["bubbles"]);
    expect(activeEffects({ ...base, dark: true, season: "summer", available: [...available] })).toEqual(["fireflies"]);
  });
  it("drops the butterfly without mouse interaction", () => {
    const i = { ...base, season: "spring" as const, available: ["petals" as const, "butterfly" as const] };
    expect(activeEffects(i)).toEqual(["petals", "butterfly"]);
    expect(activeEffects({ ...i, settings: { ...on, seasons_pointer: false } })).toEqual(["petals"]);
  });
  it("adds the plane only when sending is switched on", () => {
    const i = { ...base, season: "winter" as const, available: ["snow" as const, "plane" as const] };
    expect(activeEffects(i)).toEqual(["snow", "plane"]);
    expect(activeEffects({ ...i, settings: { ...on, seasons_send_plane: false } })).toEqual(["snow"]);
  });
  it("adds occasion effects", () => {
    expect(activeEffects({ ...base, occasion: "halloween", season: "autumn", available: ["spider"] })).toEqual(["spider"]);
  });
});
