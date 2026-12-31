import { describe, expect, it } from "vitest";
import { seasonBus } from "../bus";
import { paletteFor } from "../palette";
import type { FrameCtx, PointerState, Rect, SceneGeometry } from "../types";
import { PILE_CAP, createLeaves, gust, pileY, stepFlyer, sweepPile, type Flyer, type Resting } from "./leaves";

const flyer = (over: Partial<Flyer> = {}): Flyer => ({
  x: 100, y: 100, vx: 0, vy: 1, fall: 1, s: 8, rot: 0, vr: 0, fl: 0, t: 0, fq: 0.02, sw: 1, c: "#D9772B", sh: 0, ns: 0, ...over,
});
const ptr = (over: Partial<PointerState> = {}): PointerState => ({ x: 100, y: 100, vx: 10, vy: 0, speed: 10, inside: true, idleMs: 0, ...over });
const slot: Rect = { x: 0, y: 500, w: 216, h: 82 };

function ctx(geo: Partial<SceneGeometry> = {}, over: Partial<FrameCtx> = {}): FrameCtx {
  return {
    w: 800, h: 600, dt: 1, now: 0, pointer: null,
    geo: { ledges: [], calm: [], block: [], slot: null, anchors: {}, ...geo },
    palette: paletteFor(false), intensity: "normal", dark: false, ...over,
  };
}

describe("leaf physics", () => {
  it("gust pushes in pointer direction", () => {
    const p = flyer({ x: 150 });
    gust(p, ptr(), 1);
    expect(p.vx).toBeGreaterThan(0);
  });

  it("gust has no effect beyond radius", () => {
    const p = flyer({ x: 300 });
    gust(p, ptr(), 1);
    expect(p.vx).toBe(0);
  });

  it("speed is clamped to 12", () => {
    const p = flyer({ vx: 50, vy: 50 });
    stepFlyer(p, 0, 1);
    expect(Math.hypot(p.vx, p.vy)).toBeLessThanOrEqual(12.001);
  });

  it("leaves budget", () => {
    const e = createLeaves("leaf");
    const c = ctx();
    let max = 0;
    for (let i = 0; i < 3000; i++) {
      e.step(c);
      max = Math.max(max, e.count());
    }
    expect(max).toBeLessThanOrEqual(15);
    expect(max).toBeGreaterThan(0);
  });
});

describe("leaf pile", () => {
  it("pile grows to cap and not beyond", () => {
    const e = createLeaves("leaf");
    const c = ctx({ slot });
    for (let i = 0; i < 20000; i++) e.step(c);
    expect(e.pileCount()).toBe(PILE_CAP.normal);
  });

  it("starts with 20 leaves", () => {
    const e = createLeaves("leaf");
    e.step(ctx({ slot }));
    expect(e.pileCount()).toBeGreaterThanOrEqual(20);
  });

  it("pileY is highest in the middle", () => {
    expect(pileY(slot, 30, 108)).toBeLessThan(pileY(slot, 30, 20));
    expect(pileY(slot, 30, 108)).toBeLessThan(pileY(slot, 30, 200));
  });

  const mk = (x: number): Resting => ({ x, oy: 0, rot: 0, s: 8, c: "#D9772B", sh: 0 });

  it("sweepPile launches only leaves within 28px and only when speed >= 2", () => {
    const y = pileY(slot, 2, 100);
    const pile = [mk(100), mk(190)];
    expect(sweepPile(pile, ptr({ x: 100, y, speed: 1 }), slot)).toHaveLength(0);
    const out = sweepPile(pile, ptr({ x: 100, y, speed: 5 }), slot);
    expect(out).toHaveLength(1);
    expect(pile).toHaveLength(1);
  });

  it("swept leaves do not resettle for 50 frames", () => {
    const y = pileY(slot, 1, 100);
    const [p] = sweepPile([mk(100)], ptr({ x: 100, y }), slot);
    expect(p.ns).toBe(50);
  });
});

describe("petal bursts", () => {
  it("a burst adds petals that do not count against the budget and fade out", () => {
    const e = createLeaves("petal");
    const c = ctx();
    e.step(c);
    seasonBus.emit("burst", { kind: "petal", n: 18, from: { x: 100, y: 500, w: 64, h: 70 } });
    expect(e.count()).toBeLessThanOrEqual(1);
    for (let i = 0; i < 1200; i++) e.step(c);
    expect(e.count()).toBeLessThanOrEqual(budgetMax());
    e.dispose();
  });

  it("ignores other burst kinds and stops listening after dispose", () => {
    const e = createLeaves("petal");
    e.step(ctx());
    const before = e.count();
    seasonBus.emit("burst", { kind: "bubble", n: 6, from: { x: 0, y: 0, w: 10, h: 10 } });
    expect(e.count()).toBe(before);
    e.dispose();
    seasonBus.emit("burst", { kind: "petal", n: 6, from: { x: 0, y: 0, w: 10, h: 10 } });
    e.step(ctx());
    expect(e.count()).toBeLessThanOrEqual(before + 1);
  });
});

const budgetMax = () => 15;
