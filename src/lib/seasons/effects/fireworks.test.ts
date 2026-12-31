import { describe, expect, it } from "vitest";
import { explode, nextRocketDelay, sparkCount, stepSpark } from "./fireworks";
import type { Intensity } from "../types";

describe("fireworks", () => {
  it("delay ranges", () => {
    const want: Record<Intensity, [number, number]> = { subtle: [1800, 3000], normal: [1200, 2400], lots: [600, 1200] };
    for (const i of Object.keys(want) as Intensity[]) {
      for (let k = 0; k < 200; k++) {
        const d = nextRocketDelay(i);
        expect(d).toBeGreaterThanOrEqual(want[i][0]);
        expect(d).toBeLessThanOrEqual(want[i][1]);
      }
    }
  });

  it("burst size scales with intensity", () => {
    expect(sparkCount("normal")).toBe(44);
    expect(explode(0, 0, "lots", ["#fff"]).length).toBe(54);
    expect(sparkCount("subtle")).toBe(26);
  });

  it("sparks die out", () => {
    let alive = explode(100, 100, "normal", ["#fff", "#f00"]);
    for (let f = 0; f < 120 && alive.length; f++) alive = alive.filter((p) => stepSpark(p, 1));
    expect(alive.length).toBe(0);
  });
});
