import { seasonBus } from "../bus";
import { CALM_ALPHA, budget } from "../config";
import { inCalm } from "../geometry";
import type { Effect, PointerState, Rect } from "../types";

const BASE = 6;
const SPAWN_CHANCE = 0.012;
const DROPS = 7;

export interface Bubble {
  x: number;
  y: number;
  r: number;
  vy: number;
  ph: number;
  hue: number;
  burst?: boolean;
}
export interface Ring { x: number; y: number; r: number; a: number }
export interface Drop { x: number; y: number; vx: number; vy: number; a: number }
export interface Pop { ring: Ring; drops: Drop[] }

const rnd = (a: number, b: number) => a + Math.random() * (b - a);

export function newBubble(x: number, y: number, burst = false): Bubble {
  const b: Bubble = { x, y, r: rnd(7, 17), vy: -rnd(0.35, 0.8), ph: rnd(0, 6.3), hue: rnd(0, 360) };
  if (burst) {
    b.vy = -rnd(0.8, 1.6);
    b.burst = true;
  }
  return b;
}

export function popIfTouched(b: Bubble, ptr: PointerState | null): Pop | null {
  if (!ptr || !ptr.inside || Math.hypot(b.x - ptr.x, b.y - ptr.y) >= b.r + 3) return null;
  const drops: Drop[] = [];
  for (let k = 0; k < DROPS; k++) {
    const a = (k / DROPS) * 6.28;
    drops.push({ x: b.x + Math.cos(a) * b.r, y: b.y + Math.sin(a) * b.r, vx: Math.cos(a) * 1.6, vy: Math.sin(a) * 1.6 - 0.5, a: 1 });
  }
  return { ring: { x: b.x, y: b.y, r: b.r, a: 1 }, drops };
}

export function burstBubbles(from: Rect, n: number): Bubble[] {
  const out: Bubble[] = [];
  for (let k = 0; k < n; k++) out.push(newBubble(from.x + from.w / 2 + rnd(-10, 10), from.y + 20, true));
  return out;
}

export function createBubbles(): Effect {
  let bubbles: Bubble[] = [];
  let rings: Ring[] = [];
  let drops: Drop[] = [];
  let off: (() => void) | null = null;
  let frame = 0;

  return {
    id: "bubbles",
    step(ctx) {
      if (!off) {
        off = seasonBus.on("burst", (e) => {
          if (e.kind === "bubble") bubbles.push(...burstBubbles(e.from, e.n));
        });
      }
      const { dt, h, w, pointer } = ctx;
      frame += dt;
      if (bubbles.filter((b) => !b.burst).length < Math.max(2, budget(BASE, ctx.intensity)) && Math.random() < SPAWN_CHANCE) {
        bubbles.push(newBubble(rnd(20, Math.max(21, w - 20)), h + 20));
      }
      const alive: Bubble[] = [];
      for (const b of bubbles) {
        b.ph += 0.03 * dt;
        b.x += Math.sin(b.ph) * 0.4 * dt;
        b.y += b.vy * dt;
        if (b.y < -30) continue;
        const pop = popIfTouched(b, pointer);
        if (pop) {
          rings.push(pop.ring);
          drops.push(...pop.drops);
          continue;
        }
        alive.push(b);
      }
      bubbles = alive;
      for (const r of rings) {
        r.r += 1.3 * dt;
        r.a -= 0.09 * dt;
      }
      rings = rings.filter((r) => r.a > 0);
      for (const d of drops) {
        d.vy += 0.08 * dt;
        d.x += d.vx * dt;
        d.y += d.vy * dt;
        d.a -= 0.04 * dt;
      }
      drops = drops.filter((d) => d.a > 0);
    },
    draw(g, ctx) {
      const dark = ctx.dark;
      for (const b of bubbles) {
        const hue = b.hue + frame * 0.5;
        g.save();
        g.globalAlpha = inCalm(ctx.geo, b.x, b.y) ? CALM_ALPHA : 1;
        const grad = g.createRadialGradient(b.x - b.r * 0.35, b.y - b.r * 0.35, b.r * 0.1, b.x, b.y, b.r);
        grad.addColorStop(0, "rgba(255,255,255,.55)");
        grad.addColorStop(0.7, dark ? "rgba(160,200,255,.06)" : "rgba(140,180,240,.10)");
        grad.addColorStop(1, `hsla(${hue},80%,${dark ? 70 : 55}%,.55)`);
        g.fillStyle = grad;
        g.beginPath();
        g.arc(b.x, b.y, b.r, 0, 6.3);
        g.fill();
        g.strokeStyle = `hsla(${hue + 120},70%,${dark ? 75 : 50}%,.45)`;
        g.lineWidth = 1;
        g.stroke();
        g.fillStyle = "rgba(255,255,255,.85)";
        g.beginPath();
        g.ellipse(b.x - b.r * 0.4, b.y - b.r * 0.45, b.r * 0.22, b.r * 0.12, -0.6, 0, 6.3);
        g.fill();
        g.restore();
      }
      const tint = dark ? "190,215,255" : "120,160,230";
      for (const r of rings) {
        g.strokeStyle = `rgba(${tint},${Math.max(0, r.a * 0.6)})`;
        g.lineWidth = 1.2;
        g.beginPath();
        g.arc(r.x, r.y, r.r, 0, 6.3);
        g.stroke();
      }
      for (const d of drops) {
        g.fillStyle = `rgba(${tint},${Math.max(0, d.a * 0.7)})`;
        g.beginPath();
        g.arc(d.x, d.y, 1.4, 0, 6.3);
        g.fill();
      }
    },
    count: () => bubbles.filter((b) => !b.burst).length,
    reset() {
      bubbles = [];
      rings = [];
      drops = [];
    },
    dispose() {
      off?.();
      off = null;
    },
  };
}
