import { describe, expect, it } from "vitest";
import { anchorOf, newSpider, stepSpider } from "./spider";
import type { Ledge, PointerState, SceneGeometry } from "../types";

const anchor = { x: 400, y: 50 };
const ptr = (x: number, y: number): PointerState => ({ x, y, vx: 0, vy: 0, speed: 0, inside: true, idleMs: 0 });

function settle(s = newSpider()) {
  for (let i = 0; i < 1500; i++) stepSpider(s, null, anchor, 1);
  return s;
}

describe("spider", () => {
  it("climbs when pointer is near", () => {
    const s = settle();
    expect(s.len).toBeGreaterThan(95);
    for (let i = 0; i < 40; i++) stepSpider(s, ptr(400, 50 + s.len), anchor, 1);
    expect(s.len).toBeLessThan(5);
  });

  it("descends again after 150 frames", () => {
    const s = settle();
    stepSpider(s, ptr(400, 50 + s.len), anchor, 1);
    for (let i = 0; i < 160; i++) stepSpider(s, null, anchor, 1);
    const low = s.len;
    for (let i = 0; i < 400; i++) stepSpider(s, null, anchor, 1);
    expect(s.len).toBeGreaterThan(low + 40);
  });

  it("ignores pointer null", () => {
    const s = settle();
    stepSpider(s, null, anchor, 1);
    expect(s.up).toBe(0);
    expect(s.len).toBeGreaterThan(95);
  });

  it("hangs from the toolbar ledge below the card's right side", () => {
    const ledge = (id: string, x: number, y: number, w: number): Ledge => ({ id, x, y, w, n: 2, h: new Float32Array(2) });
    const geo = { ledges: [ledge("card", 308, 120, 584), ledge("toolbar", 300, 64, 600)], calm: [], block: [], slot: null, anchors: {} } as SceneGeometry;
    expect(anchorOf(geo, 1200)).toEqual({ x: 308 + 584 * 0.78, y: 64 });
    expect(anchorOf({ ...geo, ledges: [ledge("card", 308, 120, 584)] }, 1200)).toBeNull();
  });
});
