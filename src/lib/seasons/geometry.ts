import type { Ledge, Rect, SceneGeometry } from "./types";

const CELL = 3;

export function buildLedge(id: string, r: Rect, prev?: Ledge, inset = 8): Ledge {
  const x = r.x + inset;
  const w = r.w - 2 * inset;
  const n = Math.max(2, Math.floor(w / CELL));
  const h = prev && prev.n === n ? prev.h : new Float32Array(n);
  return { id, x, y: r.y, w, n, h };
}

function rectOf(el: Element, origin: { x: number; y: number }): Rect {
  const b = el.getBoundingClientRect();
  return { x: b.left - origin.x, y: b.top - origin.y, w: b.width, h: b.height };
}

function visible(root: ParentNode, selector: string): HTMLElement[] {
  return Array.from(root.querySelectorAll<HTMLElement>(selector)).filter((el) => el.offsetParent !== null);
}

export function readGeometry(root: ParentNode, origin: { x: number; y: number }, prev?: SceneGeometry): SceneGeometry {
  const old = new Map((prev?.ledges ?? []).map((l) => [l.id, l]));
  const ledges = visible(root, "[data-season-ledge]").map((el) => {
    const id = el.dataset.seasonLedge ?? "";
    const inset = el.dataset.seasonInset !== undefined ? Number(el.dataset.seasonInset) : 8;
    return buildLedge(id, rectOf(el, origin), old.get(id), inset);
  });
  const anchors: Record<string, Rect> = {};
  for (const el of visible(root, "[data-season-anchor]")) anchors[el.dataset.seasonAnchor ?? ""] = rectOf(el, origin);
  const slotEl = visible(root, "[data-season-slot]")[0];
  return {
    ledges,
    calm: visible(root, "[data-season-calm]").map((el) => rectOf(el, origin)),
    block: visible(root, "[data-season-block]").map((el) => rectOf(el, origin)),
    slot: slotEl ? rectOf(slotEl, origin) : null,
    anchors,
  };
}

function inside(rects: Rect[], x: number, y: number): boolean {
  return rects.some((r) => x >= r.x && x <= r.x + r.w && y >= r.y && y <= r.y + r.h);
}

export function inCalm(geo: SceneGeometry, x: number, y: number): boolean {
  return inside(geo.calm, x, y);
}

export function inBlock(geo: SceneGeometry, x: number, y: number): boolean {
  return inside(geo.block, x, y);
}
