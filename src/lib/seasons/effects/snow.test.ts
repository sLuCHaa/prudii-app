import { describe, expect, it } from "vitest";
import { buildLedge } from "../geometry";
import { paletteFor } from "../palette";
import type { FrameCtx, Ledge, SceneGeometry } from "../types";
import { addSnow, createSnow, landingCell, maxSnow, wipeSnow } from "./snow";

const ledge = (): Ledge => buildLedge("compose", { x: 0, y: 100, w: 216, h: 0 });

function ctx(over: Partial<FrameCtx> = {}, geo?: Partial<SceneGeometry>): FrameCtx {
  return {
    w: 800,
    h: 600,
    dt: 1,
    now: 0,
    pointer: null,
    geo: { ledges: [], calm: [], block: [], slot: null, anchors: {}, ...geo },
    palette: paletteFor(false),
    intensity: "normal",
    dark: false,
    ...over,
  };
}

describe("snow helpers", () => {
  it("maxSnow scales by intensity and toolbar", () => {
    expect(maxSnow("subtle", "compose")).toBe(5);
    expect(maxSnow("normal", "compose")).toBe(9);
    expect(maxSnow("lots", "compose")).toBe(13);
    expect(maxSnow("normal", "toolbar")).toBeCloseTo(6.75);
  });

  it("addSnow caps at max", () => {
    const l = ledge();
    for (let i = 0; i < 100; i++) addSnow(l, 5, 1, 9);
    expect(Math.max(...l.h)).toBe(9);
  });

  it("addSnow spreads to neighbours", () => {
    const l = ledge();
    addSnow(l, 5, 1, 9);
    expect(l.h[5]).toBeCloseTo(1);
    expect(l.h[4]).toBeCloseTo(0.6);
    expect(l.h[3]).toBeCloseTo(0.25);
  });

  it("wipeSnow removes near pointer only", () => {
    const l = ledge();
    l.h.fill(5);
    const px = l.x + 30 * 3 + 1;
    const got = wipeSnow(l, px, 4, 1);
    expect(got).toBeGreaterThan(0);
    for (let j = 25; j <= 35; j++) expect(l.h[j]).toBeLessThan(5);
    expect(l.h[0]).toBe(5);
  });

  it("wipeSnow ignores slow pointers", () => {
    const l = ledge();
    l.h.fill(5);
    expect(wipeSnow(l, 50, 1, 1)).toBe(0);
    expect(l.h.every((v) => v === 5)).toBe(true);
  });

  it("landingCell finds the crossed cell", () => {
    const l = ledge();
    expect(landingCell(l, l.x + 10, 90, 101, 9)).toBe(3);
    expect(landingCell(l, l.x + 10, 80, 90, 9)).toBe(-1);
  });

  it("landingCell refuses full cells and outside x", () => {
    const l = ledge();
    l.h[3] = 9;
    expect(landingCell(l, l.x + 10, 80, 100, 9)).toBe(-1);
    expect(landingCell(l, l.x - 5, 90, 101, 9)).toBe(-1);
    expect(landingCell(l, l.x + l.w + 5, 90, 101, 9)).toBe(-1);
  });
});

describe("createSnow", () => {
  it("snow budget", () => {
    const s = createSnow();
    const c = ctx();
    for (let i = 0; i < 2000; i++) {
      c.now = i * 16;
      s.step(c);
      expect(s.count()).toBeLessThanOrEqual(110);
    }
    expect(s.count()).toBeGreaterThan(20);
  });

  it("settles on a ledge but not in a calm zone", () => {
    const l = ledge();
    const s = createSnow();
    const geo = { ledges: [l] };
    for (let i = 0; i < 3000; i++) s.step(ctx({ w: 216 }, geo));
    expect(Math.max(...l.h)).toBeGreaterThan(0);

    const l2 = ledge();
    const s2 = createSnow();
    for (let i = 0; i < 3000; i++) s2.step(ctx({ w: 216 }, { ledges: [l2], calm: [{ x: -50, y: 0, w: 400, h: 600 }] }));
    expect(Math.max(...l2.h)).toBe(0);
  });

  it("static frame fills caps below max", () => {
    const l = ledge();
    const s = createSnow();
    const g = { fillStyle: "", strokeStyle: "", lineWidth: 0, beginPath() {}, moveTo() {}, lineTo() {}, closePath() {}, fill() {}, stroke() {} };
    s.staticFrame?.(g as unknown as CanvasRenderingContext2D, ctx({}, { ledges: [l] }));
    const m = Math.max(...l.h);
    expect(m).toBeGreaterThan(0);
    expect(m).toBeLessThanOrEqual(9 * 0.55 + 1e-6);
  });
});
