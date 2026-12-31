import { afterEach, describe, expect, it, vi } from "vitest";
import { seasonBus } from "./bus";
import { SeasonEngine } from "./engine";
import { paletteFor } from "./palette";
import { createBubbles } from "./effects/bubbles";
import { createFireflies } from "./effects/fireflies";
import { createLeaves } from "./effects/leaves";
import { createPlane } from "./effects/plane";
import { createSnow } from "./effects/snow";
import type { Effect, FrameCtx } from "./types";

const rect = { x: 10, y: 10, w: 10, h: 10 };

function ctxAt(t: number): FrameCtx {
  return {
    w: 1000,
    h: 700,
    dt: 3,
    now: t,
    pointer: null,
    geo: { ledges: [], calm: [], block: [], slot: null, anchors: {} },
    palette: paletteFor(false),
    intensity: "lots",
    dark: false,
  };
}

function canvas() {
  const g = { clearRect() {}, setTransform() {}, save() {}, restore() {}, beginPath() {}, rect() {}, clip() {} };
  return { getContext: () => g, width: 0, height: 0 } as unknown as HTMLCanvasElement;
}

function rafStub() {
  let cb: FrameRequestCallback | null = null;
  return {
    raf: (f: FrameRequestCallback) => {
      cb = f;
      return 1;
    },
    caf: () => {
      cb = null;
    },
    tick: (t: number) => {
      const f = cb;
      cb = null;
      f?.(t);
    },
  };
}

afterEach(() => seasonBus.setActive(true));

describe("pause", () => {
  it("bus events are dropped while the engine is paused", () => {
    const r = rafStub();
    const engine = new SeasonEngine(canvas(), r);
    const handler = vi.fn();
    const off = seasonBus.on("plane", handler);
    engine.setEffects([createSnow()]);
    engine.setState({ focused: false });
    seasonBus.emit("plane", { from: rect, to: null });
    expect(handler).not.toHaveBeenCalled();
    engine.setState({ focused: true });
    seasonBus.emit("plane", { from: rect, to: null });
    expect(handler).toHaveBeenCalledTimes(1);
    off();
    engine.destroy();
  });

  it("a plane sent while minimized does not fly after restoring", () => {
    const r = rafStub();
    const engine = new SeasonEngine(canvas(), r);
    const plane = createPlane();
    engine.setEffects([plane]);
    engine.setState({ focused: false });
    seasonBus.emit("plane", { from: rect, to: null });
    engine.setState({ focused: true });
    r.tick(1000);
    r.tick(1016);
    expect(plane.count()).toBe(0);
    engine.destroy();
  });

  it("the first frame after a long pause advances at most 3 frames", () => {
    const r = rafStub();
    const engine = new SeasonEngine(canvas(), r);
    const dts: number[] = [];
    engine.setEffects([{ id: "snow", step: (c) => dts.push(c.dt), draw() {}, count: () => 0, reset() {} }]);
    r.tick(1000);
    r.tick(1016);
    engine.setState({ focused: false });
    engine.setState({ focused: true });
    r.tick(1000 + 6 * 3600 * 1000);
    r.tick(1000 + 6 * 3600 * 1000 + 16);
    expect(Math.max(...dts)).toBeLessThanOrEqual(3);
  });

  it("long runs keep the particle counts bounded", () => {
    const effects = [createSnow(), createLeaves("leaf"), createLeaves("petal"), createBubbles(), createFireflies()];
    const counts = effects.map(() => [0, 0]);
    for (let f = 1; f <= 20000; f++) {
      effects.forEach((e, i) => {
        e.step(ctxAt(f * 50));
        if (f === 5000) counts[i][0] = e.count();
        if (f === 20000) counts[i][1] = e.count();
      });
    }
    counts.forEach(([early, late]) => expect(late).toBeLessThanOrEqual(Math.max(early * 1.5, early + 10)));
    effects.forEach((e) => e.dispose?.());
  });
});
