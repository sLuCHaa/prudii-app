import { describe, expect, it } from "vitest";
import { seasonBus } from "../bus";
import type { FrameCtx, Rect } from "../types";
import { PLANE_END, PLANE_FRAMES, createPlane, planeLoop, planePos } from "./plane";

const from = { x: 760, y: 560 };
const W = 800;
const loop = planeLoop(from, W);
const rect = (x: number, y: number): Rect => ({ x, y, w: 0, h: 0 });
const ctx = { w: W, h: 600, dt: 1 } as FrameCtx;

describe("plane", () => {
  it("starts at from", () => {
    const p = planePos(0, from, loop, null, W);
    expect(p).toEqual(from);
  });

  it("ends at to when given", () => {
    const to = { x: 60, y: 300 };
    const p = planePos(PLANE_END, from, loop, to, W);
    expect(Math.hypot(p.x - to.x, p.y - to.y)).toBeLessThan(2);
  });

  it("exits right when to is null", () => {
    expect(planePos(PLANE_END, from, loop, null, W).x).toBeGreaterThan(W);
  });

  it("loop centre stays inside window", () => {
    for (const x of [0, 40, 400, 760, 800]) {
      const l = planeLoop({ x, y: 560 }, W);
      expect(l.cx - l.r).toBeGreaterThanOrEqual(0);
      expect(l.cx + l.r).toBeLessThanOrEqual(W);
      expect(l.cy - l.r).toBeGreaterThanOrEqual(0);
    }
  });

  it("only one plane at a time", () => {
    const e = createPlane();
    seasonBus.emit("plane", { from: rect(760, 560), to: null });
    e.step(ctx);
    seasonBus.emit("plane", { from: rect(100, 100), to: null });
    expect(e.count()).toBe(1);
    for (let i = 0; i < PLANE_FRAMES * PLANE_END + 2; i++) e.step(ctx);
    expect(e.count()).toBe(0);
    e.dispose?.();
    seasonBus.emit("plane", { from: rect(760, 560), to: null });
    expect(e.count()).toBe(0);
  });
});
