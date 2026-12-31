import { describe, expect, it, vi } from "vitest";
import { budget } from "./config";
import { SeasonEngine, shouldRun } from "./engine";
import type { Effect, FrameCtx } from "./types";

const ok = { enabled: true, reducedMotion: false, hidden: false, focused: true, hasEffects: true };

function fakeEffect(onStep?: (c: FrameCtx) => void, event = false): Effect & { draws: number } {
  const e = {
    id: "snow" as const,
    draws: 0,
    step(c: FrameCtx) { onStep?.(c); },
    draw() { e.draws++; },
    count: () => 0,
    reset() {},
  };
  return event ? Object.assign(e, { event: true as const }) : e;
}

function fakeCanvas() {
  const calls: string[] = [];
  const g = {
    clearRect: () => calls.push("clear"),
    save: () => calls.push("save"),
    restore: () => calls.push("restore"),
    beginPath: () => calls.push("begin"),
    rect: () => calls.push("rect"),
    clip: (rule: string) => calls.push(`clip:${rule}`),
    setTransform: () => {},
  };
  return { canvas: { getContext: () => g, width: 0, height: 0 } as unknown as HTMLCanvasElement, calls };
}

function fakeRaf() {
  let n = 0;
  let cb: FrameRequestCallback | null = null;
  const raf = vi.fn((f: FrameRequestCallback) => { cb = f; return ++n; });
  const caf = vi.fn();
  return { raf, caf, tick: (t: number) => { const f = cb; cb = null; f?.(t); } };
}

describe("shouldRun", () => {
  it("is true only when everything allows it", () => {
    expect(shouldRun(ok)).toBe(true);
    expect(shouldRun({ ...ok, enabled: false })).toBe(false);
    expect(shouldRun({ ...ok, reducedMotion: true })).toBe(false);
    expect(shouldRun({ ...ok, hidden: true })).toBe(false);
    expect(shouldRun({ ...ok, focused: false })).toBe(false);
    expect(shouldRun({ ...ok, hasEffects: false })).toBe(false);
  });
});

describe("SeasonEngine", () => {
  it("engine does not request frames while paused", () => {
    const { canvas } = fakeCanvas();
    const r = fakeRaf();
    const engine = new SeasonEngine(canvas, { raf: r.raf, caf: r.caf });
    engine.setState({ focused: false });
    engine.setEffects([fakeEffect()]);
    expect(r.raf).not.toHaveBeenCalled();
    engine.setState({ focused: true });
    expect(r.raf).toHaveBeenCalledTimes(1);
    engine.setState({ hidden: true });
    expect(r.caf).toHaveBeenCalledWith(1);
    expect(engine.isRunning()).toBe(false);
  });

  it("dt is capped at 3", () => {
    const { canvas } = fakeCanvas();
    const r = fakeRaf();
    const dts: number[] = [];
    const engine = new SeasonEngine(canvas, { raf: r.raf, caf: r.caf });
    engine.setEffects([fakeEffect((c) => dts.push(c.dt))]);
    r.tick(0);
    r.tick(1000);
    expect(dts[1]).toBe(3);
  });

  it("engine clips ambient effects out of block zones", () => {
    const { canvas, calls } = fakeCanvas();
    const r = fakeRaf();
    const engine = new SeasonEngine(canvas, { raf: r.raf, caf: r.caf });
    const ambient = fakeEffect();
    const event = fakeEffect(undefined, true);
    engine.setGeometry({ ledges: [], calm: [], block: [{ x: 10, y: 0, w: 50, h: 80 }], slot: null, anchors: {} });
    engine.setEffects([ambient, event]);
    r.tick(0);
    expect(calls.filter((c) => c === "clip:evenodd")).toHaveLength(1);
    expect(calls.filter((c) => c === "save")).toHaveLength(1);
    expect(ambient.draws).toBe(1);
    expect(event.draws).toBe(1);
  });

  it("does not clip when there are no block zones", () => {
    const { canvas, calls } = fakeCanvas();
    const r = fakeRaf();
    const engine = new SeasonEngine(canvas, { raf: r.raf, caf: r.caf });
    engine.setEffects([fakeEffect()]);
    r.tick(0);
    expect(calls.some((c) => c.startsWith("clip"))).toBe(false);
  });
});

describe("static frame", () => {
  it("paints once without a frame loop under reduced motion", () => {
    const { canvas } = fakeCanvas();
    const r = fakeRaf();
    const engine = new SeasonEngine(canvas, { raf: r.raf, caf: r.caf });
    const painted = vi.fn();
    const e = { ...fakeEffect(), staticFrame: painted };
    engine.setState({ reducedMotion: true });
    engine.setEffects([e]);
    expect(painted).toHaveBeenCalledTimes(1);
    expect(r.raf).not.toHaveBeenCalled();
    engine.setState({ reducedMotion: false });
    expect(r.raf).toHaveBeenCalledTimes(1);
  });
});

describe("budget", () => {
  it("scales with intensity", () => {
    expect(budget(80, "lots")).toBe(160);
    expect(budget(80, "subtle")).toBe(36);
    expect(budget(80, "normal")).toBe(80);
  });
});
