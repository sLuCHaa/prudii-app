import { describe, expect, it } from "vitest";
import { BUTTERFLY_IDLE_MS, newButterfly, stepButterfly, type Butterfly } from "./butterfly";
import type { PointerState } from "../types";

const ptr = (over: Partial<PointerState> = {}): PointerState => ({ x: 400, y: 300, vx: 0, vy: 0, speed: 0, inside: true, idleMs: 0, ...over });
const flying = (over: Partial<Butterfly> = {}): Butterfly => ({ ...newButterfly(), st: "fly", x: 100, y: 100, ...over });

describe("butterfly", () => {
  it("stays away while pointer moves", () => {
    const b = newButterfly();
    stepButterfly(b, ptr({ idleMs: 200 }), 800, 600, 1);
    expect(b.st).toBe("away");
  });

  it("starts flying after 1400ms idle", () => {
    const b = newButterfly();
    stepButterfly(b, ptr({ idleMs: BUTTERFLY_IDLE_MS + 100 }), 800, 600, 1);
    expect(b.st).toBe("fly");
  });

  it("sits when within 4px of target", () => {
    const b = flying({ x: 400 + 16 + 2, y: 300 - 14 });
    stepButterfly(b, ptr({ idleMs: 2000 }), 800, 600, 1);
    expect(b.st).toBe("sit");
  });

  it("flees when pointer moves more than 7px", () => {
    const b = flying({ st: "sit", sx: 400, sy: 300, x: 416, y: 286 });
    stepButterfly(b, ptr({ x: 405, idleMs: 0 }), 800, 600, 1);
    expect(b.st).toBe("sit");
    stepButterfly(b, ptr({ x: 409, idleMs: 0 }), 800, 600, 1);
    expect(b.st).toBe("flee");
  });

  it("returns to away after leaving the window", () => {
    const b = flying({ st: "sit", sx: 400, sy: 300, x: 416, y: 286 });
    stepButterfly(b, ptr({ inside: false }), 800, 600, 1);
    expect(b.st).toBe("flee");
    for (let i = 0; i < 400 && b.st !== "away"; i++) stepButterfly(b, ptr({ inside: false }), 800, 600, 1);
    expect(b.st).toBe("away");
  });

  it("pointer null keeps it away", () => {
    const b = newButterfly();
    stepButterfly(b, null, 800, 600, 1);
    expect(b.st).toBe("away");
  });
});
