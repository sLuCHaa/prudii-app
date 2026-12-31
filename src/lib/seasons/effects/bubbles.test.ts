import { describe, expect, it } from "vitest";
import { createBubbles, newBubble, popIfTouched } from "./bubbles";
import { paletteFor } from "../palette";
import type { FrameCtx, PointerState } from "../types";

const ptr = (x: number, y: number): PointerState => ({ x, y, vx: 0, vy: 0, speed: 0, inside: true, idleMs: 0 });
const ctx = (over: Partial<FrameCtx> = {}): FrameCtx => ({
  w: 800, h: 600, dt: 1, now: 0, pointer: null,
  geo: { ledges: [], calm: [], block: [], slot: null, anchors: {} },
  palette: paletteFor(false), intensity: "normal", dark: false, ...over,
});

describe("bubbles", () => {
  it("pops on touch", () => {
    const b = newBubble(100, 100);
    const pop = popIfTouched(b, ptr(100 + b.r + 2, 100));
    expect(pop).not.toBeNull();
    expect(pop?.drops).toHaveLength(7);
    expect(popIfTouched(b, ptr(100 + b.r + 4, 100))).toBeNull();
  });

  it("does not pop with pointer null", () => {
    expect(popIfTouched(newBubble(100, 100), null)).toBeNull();
  });

  it("bubbles leave at top and are removed", () => {
    const e = createBubbles();
    e.step(ctx({ h: 10 }));
    for (let i = 0; i < 4000 && e.count() > 0; i++) e.step(ctx({ h: 10, w: 800 }));
    // spawn is random; once all present ones passed the top the count reaches zero at least once
    let seen0 = false;
    for (let i = 0; i < 4000 && !seen0; i++) {
      e.step(ctx({ h: 10 }));
      seen0 = e.count() === 0;
    }
    expect(seen0).toBe(true);
  });

  it("budget normal <= 6", () => {
    const e = createBubbles();
    for (let i = 0; i < 3000; i++) e.step(ctx({ h: 100000 }));
    expect(e.count()).toBeLessThanOrEqual(6);
    expect(e.count()).toBeGreaterThan(0);
  });
});
