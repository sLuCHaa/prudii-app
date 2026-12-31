import { seasonBus } from "../bus";
import type { Effect, Point, Rect } from "../types";

export interface Loop { cx: number; cy: number; r: number }

export const PLANE_FRAMES = 120;
export const PLANE_END = 1.25;
const TRAIL = 34;

export function planeLoop(from: Point, w: number): Loop {
  const r = 38;
  return { cx: Math.max(r, Math.min(from.x + 130, w - 70)), cy: Math.max(from.y - 120, 80), r };
}

export function planePos(t: number, from: Point, loop: Loop, to: Point | null, w: number): Point {
  const { cx, cy, r } = loop;
  if (t < 0.35) {
    const u = t / 0.35;
    const e = u * u * (3 - 2 * u);
    return { x: from.x + (cx - from.x) * e, y: from.y + (cy + r - from.y) * e - Math.sin(u * Math.PI) * 30 };
  }
  if (t < 0.7) {
    const a = ((t - 0.35) / 0.35) * Math.PI * 2;
    return { x: cx + Math.sin(a) * r, y: cy + Math.cos(a) * r };
  }
  const u = Math.min(1, (t - 0.7) / (PLANE_END - 0.7));
  if (to) {
    const e = u * u * (3 - 2 * u);
    return { x: cx + (to.x - cx) * e, y: cy + r + (to.y - cy - r) * e };
  }
  return { x: cx + (w + 80 - cx) * u * u + u * 60, y: cy + r - (cy + r + 60) * u };
}

const centre = (r: Rect): Point => ({ x: r.x + r.w / 2, y: r.y + r.h / 2 });

interface Flight { t: number; from: Point; to: Point | null; loop: Loop | null; x: number; y: number; a: number; trail: Point[] }

export function createPlane(): Effect {
  let f: Flight | null = null;
  const off = seasonBus.on("plane", (e) => {
    if (f) return;
    const from = centre(e.from);
    f = { t: 0, from, to: e.to ? centre(e.to) : null, loop: null, x: from.x, y: from.y, a: -1, trail: [] };
  });
  return {
    id: "plane",
    event: true,
    step(ctx) {
      if (!f) return;
      f.loop ??= planeLoop(f.from, ctx.w);
      f.t += ctx.dt / PLANE_FRAMES;
      const p = planePos(f.t, f.from, f.loop, f.to, ctx.w);
      f.a = Math.atan2(p.y - f.y, p.x - f.x);
      f.x = p.x;
      f.y = p.y;
      f.trail.push(p);
      if (f.trail.length > TRAIL) f.trail.shift();
      if (f.t > PLANE_END) f = null;
    },
    draw(g, ctx) {
      if (!f) return;
      const [r, gr, b] = ctx.dark ? [224, 118, 76] : [180, 82, 46];
      const landing = f.to && f.t > 1.1 ? Math.max(0, (PLANE_END - f.t) / (PLANE_END - 1.1)) : 1;
      g.save();
      g.globalAlpha = landing;
      g.setLineDash([2, 4]);
      g.lineWidth = 1.2;
      for (let k = 1; k < f.trail.length; k++) {
        g.strokeStyle = `rgba(${r},${gr},${b},${(k / f.trail.length) * 0.6})`;
        g.beginPath();
        g.moveTo(f.trail[k - 1].x, f.trail[k - 1].y);
        g.lineTo(f.trail[k].x, f.trail[k].y);
        g.stroke();
      }
      g.setLineDash([]);
      g.translate(f.x, f.y);
      g.rotate(f.a);
      g.fillStyle = ctx.dark ? "#F4F4F5" : "#FFFFFF";
      g.strokeStyle = `rgb(${r},${gr},${b})`;
      g.lineWidth = 1.2;
      g.beginPath();
      g.moveTo(13, 0);
      g.lineTo(-10, -8);
      g.lineTo(-5, 0);
      g.lineTo(-10, 8);
      g.closePath();
      g.fill();
      g.stroke();
      g.beginPath();
      g.moveTo(13, 0);
      g.lineTo(-5, 0);
      g.stroke();
      g.restore();
    },
    count: () => (f ? 1 : 0),
    reset() {
      f = null;
    },
    dispose: off,
  };
}
