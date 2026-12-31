import { describe, expect, it } from "vitest";
import { newStar, nextDelay, stepStar } from "./shootingStar";

describe("shooting star", () => {
  it("next delay is between 500 and 1400 frames", () => {
    for (let i = 0; i < 200; i++) {
      const d = nextDelay();
      expect(d).toBeGreaterThanOrEqual(500);
      expect(d).toBeLessThanOrEqual(1400);
    }
  });

  it("star dies after its life", () => {
    const s = newStar(800, 600);
    let n = 0;
    while (stepStar(s, 1) && n < 100) n++;
    expect(n).toBeLessThan(41);
    expect(stepStar(s, 1)).toBe(false);
  });
});
