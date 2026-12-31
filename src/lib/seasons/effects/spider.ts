import type { Effect, Point, PointerState, SceneGeometry } from "../types";

export interface Spider { len: number; up: number; t: number }

const BASE = 110;
const NEAR = 70;
const RISE_FRAMES = 150;

export const newSpider = (): Spider => ({ len: 0, up: 0, t: 0 });

export function stepSpider(s: Spider, ptr: PointerState | null, anchor: Point, dt: number): void {
  s.t += dt;
  if (ptr && ptr.inside && Math.hypot(ptr.x - anchor.x, ptr.y - (anchor.y + s.len)) < NEAR) s.up = RISE_FRAMES;
  if (s.up > 0) {
    s.up -= dt;
    s.len += (0 - s.len) * 0.12 * dt;
  } else {
    s.len += (BASE + Math.sin(s.t * 0.02) * 8 - s.len) * 0.01 * dt;
  }
}

export function drawSpider(g: CanvasRenderingContext2D, s: Spider, anchor: Point, dark: boolean): void {
  const x = anchor.x + Math.sin(s.t * 0.03) * 2;
  const y = anchor.y + s.len;
  g.save();
  g.strokeStyle = dark ? "rgba(220,220,230,.45)" : "rgba(60,60,70,.45)";
  g.lineWidth = 0.8;
  g.beginPath();
  g.moveTo(anchor.x, anchor.y);
  g.lineTo(x, y);
  g.stroke();
  if (s.len >= 4) {
    g.translate(x, y + 5);
    const col = dark ? "#C9C9D3" : "#2B2B30";
    g.strokeStyle = col;
    g.fillStyle = col;
    g.lineWidth = 1.1;
    const wig = Math.sin(s.t * 0.2) * 0.15;
    for (const sg of [-1, 1]) {
      for (let k = 0; k < 4; k++) {
        const a = -0.7 + k * 0.45 + wig * (k % 2 ? 1 : -1);
        g.beginPath();
        g.moveTo(0, 0);
        g.quadraticCurveTo(sg * 7 * Math.cos(a), -4 + k * 2.5, sg * 11 * Math.cos(a * 0.8), k * 3 - 3);
        g.stroke();
      }
    }
    g.beginPath();
    g.arc(0, -3, 3, 0, 6.3);
    g.fill();
    g.beginPath();
    g.ellipse(0, 3, 4.2, 5, 0, 0, 6.3);
    g.fill();
    g.fillStyle = "#E0764C";
    g.beginPath();
    g.arc(-1.2, -3.6, 0.8, 0, 6.3);
    g.arc(1.2, -3.6, 0.8, 0, 6.3);
    g.fill();
  }
  g.restore();
}

export function anchorOf(geo: SceneGeometry, w: number): Point | null {
  const bar = geo.ledges.find((l) => l.id === "toolbar");
  if (!bar) return null;
  const card = geo.ledges.find((l) => l.id === "card");
  return { x: card ? card.x + card.w * 0.78 : w * 0.78, y: bar.y };
}

export function createSpider(): Effect {
  const s = newSpider();
  return {
    id: "spider",
    step(ctx) {
      const a = anchorOf(ctx.geo, ctx.w);
      if (a) stepSpider(s, ctx.pointer, a, ctx.dt);
    },
    draw(g, ctx) {
      const a = anchorOf(ctx.geo, ctx.w);
      if (a) drawSpider(g, s, a, ctx.dark);
    },
    count: () => 1,
    reset() {
      s.len = 0;
      s.up = 0;
      s.t = 0;
    },
  };
}
