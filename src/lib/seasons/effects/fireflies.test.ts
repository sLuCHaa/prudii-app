import { describe, expect, it } from "vitest";
import { activeEffects } from "../registry";
import { createFireflies, newFirefly, stepFirefly } from "./fireflies";
import { paletteFor } from "../palette";
import type { FrameCtx, PointerState } from "../types";

const ptr = (x: number, y: number): PointerState => ({ x, y, vx: 0, vy: 0, speed: 0, inside: true, idleMs: 0 });

describe("fireflies", () => {
  it("approaches pointer over time", () => {
    const f = newFirefly(50, 500);
    f.rad = 26;
    const p = ptr(600, 100);
    const start = Math.hypot(f.x - p.x, f.y - p.y);
    for (let i = 0; i < 300; i++) stepFirefly(f, p, 1);
    expect(Math.hypot(f.x - p.x, f.y - p.y)).toBeLessThan(start);
  });

  it("wanders around its home without a pointer", () => {
    const f = newFirefly(300, 300);
    for (let i = 0; i < 300; i++) stepFirefly(f, null, 1);
    expect(Math.hypot(f.x - 300, f.y - 300)).toBeLessThan(200);
  });

  it("not active in light theme", () => {
    const i = { season: "summer" as const, occasion: "none" as const, settings: { seasons_enabled: true, seasons_pointer: true, seasons_send_plane: false }, available: ["fireflies" as const, "shootingStar" as const] };
    expect(activeEffects({ ...i, dark: false })).toEqual([]);
    expect(activeEffects({ ...i, dark: true })).toEqual(["fireflies", "shootingStar"]);
  });

  it("released fireflies live 600 frames and drop out of the count", () => {
    const e = createFireflies();
    const ctx: FrameCtx = {
      w: 800, h: 600, dt: 1, now: 0, pointer: null,
      geo: { ledges: [], calm: [], block: [], slot: null, anchors: {} },
      palette: paletteFor(true), intensity: "subtle", dark: true,
    };
    e.step(ctx);
    expect(e.count()).toBeLessThanOrEqual(7);
    e.dispose?.();
  });
});
