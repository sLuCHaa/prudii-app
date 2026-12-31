import { describe, expect, it } from "vitest";
import { buildLedge, inBlock, inCalm, readGeometry } from "./geometry";

function stub(el: HTMLElement, r: { x: number; y: number; w: number; h: number }) {
  el.getBoundingClientRect = () => ({ left: r.x, top: r.y, width: r.w, height: r.h, right: r.x + r.w, bottom: r.y + r.h, x: r.x, y: r.y, toJSON() {} });
  Object.defineProperty(el, "offsetParent", { get: () => document.body });
}

describe("geometry", () => {
  it("builds a ledge with inset and cells", () => {
    const l = buildLedge("card", { x: 100, y: 50, w: 308, h: 20 });
    expect(l.x).toBe(108);
    expect(l.w).toBe(292);
    expect(l.n).toBe(97);
    expect(l.y).toBe(50);
    expect(l.h).toHaveLength(97);
    expect(Array.from(l.h).every((v) => v === 0)).toBe(true);
  });

  it("buildLedge keeps heights only when cell count matches", () => {
    const first = buildLedge("card", { x: 0, y: 0, w: 308, h: 20 });
    first.h[3] = 4;
    expect(buildLedge("card", { x: 0, y: 0, w: 308, h: 20 }, first).h[3]).toBe(4);
    expect(buildLedge("card", { x: 0, y: 0, w: 200, h: 20 }, first).h[3]).toBe(0);
  });

  it("readGeometry reads block zones", () => {
    const root = document.createElement("div");
    root.innerHTML = `<div id="a" data-season-ledge="compose"></div><div id="b" data-season-ledge="tools"></div>
      <div id="c" data-season-calm></div><div id="d" data-season-block></div><div id="e" data-season-anchor="sent"></div>
      <div id="f" data-season-ledge="hidden"></div>`;
    document.body.appendChild(root);
    stub(root.querySelector("#a")!, { x: 10, y: 20, w: 100, h: 30 });
    stub(root.querySelector("#b")!, { x: 10, y: 400, w: 100, h: 30 });
    stub(root.querySelector("#c")!, { x: 300, y: 100, w: 400, h: 300 });
    stub(root.querySelector("#d")!, { x: 200, y: 50, w: 250, h: 500 });
    stub(root.querySelector("#e")!, { x: 12, y: 200, w: 90, h: 24 });
    const geo = readGeometry(root, { x: 0, y: 10 });
    root.remove();
    expect(geo.ledges.map((l) => l.id)).toEqual(["compose", "tools"]);
    expect(geo.ledges[0].y).toBe(10);
    expect(geo.calm).toEqual([{ x: 300, y: 90, w: 400, h: 300 }]);
    expect(geo.block).toEqual([{ x: 200, y: 40, w: 250, h: 500 }]);
    expect(geo.anchors.sent).toEqual({ x: 12, y: 190, w: 90, h: 24 });
    expect(geo.slot).toBeNull();
  });

  it("tells whether a point is in a calm or block zone", () => {
    const geo = { ledges: [], calm: [{ x: 0, y: 0, w: 10, h: 10 }], block: [{ x: 50, y: 50, w: 10, h: 10 }], slot: null, anchors: {} };
    expect(inCalm(geo, 5, 5)).toBe(true);
    expect(inCalm(geo, 20, 5)).toBe(false);
    expect(inBlock(geo, 55, 55)).toBe(true);
    expect(inBlock(geo, 5, 5)).toBe(false);
  });
});
