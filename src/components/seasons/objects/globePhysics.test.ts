import { describe, expect, it } from "vitest";
import { GLOBE_CX, GLOBE_CY, GLOBE_R, createGlobe, shake, stepGlobe } from "./globePhysics";

describe("globePhysics", () => {
  it("flakes stay inside the dome", () => {
    const g = createGlobe();
    shake(g, 3);
    for (let i = 0; i < 500; i++) stepGlobe(g, 1);
    for (const f of g.flakes) expect(Math.hypot(f.x - GLOBE_CX, f.y - GLOBE_CY)).toBeLessThanOrEqual(GLOBE_R);
  });

  it("globe comes to rest", () => {
    const g = createGlobe();
    shake(g, 2.4);
    let steps = 0;
    while (stepGlobe(g, 1) && steps < 1200) steps++;
    expect(steps).toBeLessThan(1200);
    expect(stepGlobe(g, 1)).toBe(false);
  });

  it("a fresh globe is at rest", () => {
    expect(stepGlobe(createGlobe(), 1)).toBe(false);
  });
});
