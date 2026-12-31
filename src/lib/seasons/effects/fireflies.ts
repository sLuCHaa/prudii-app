import { seasonBus } from "../bus";
import { CALM_ALPHA, budget } from "../config";
import { inCalm } from "../geometry";
import type { Effect, PointerState, Rect } from "../types";

const BASE = 14;
const SPAWN_CHANCE = 0.05;
export const BURST_LIFE = 600;

export interface Firefly {
  x: number;
  y: number;
  vx: number;
  vy: number;
  hx: number;
  hy: number;
  t: number;
  ph: number;
  fq: number;
  ang: number;
  as: number;
  rad: number;
  life?: number;
}

const rnd = (a: number, b: number) => a + Math.random() * (b - a);

export function newFirefly(x: number, y: number): Firefly {
  return { x, y, vx: 0, vy: 0, hx: x, hy: y, t: rnd(0, 999), ph: rnd(0, 6.3), fq: rnd(0.03, 0.07), ang: rnd(0, 6.3), as: rnd(-0.02, 0.02) || 0.01, rad: rnd(26, 90) };
}

export function stepFirefly(f: Firefly, ptr: PointerState | null, dt: number): void {
  f.t += dt;
  let tx: number;
  let ty: number;
  if (ptr && ptr.inside) {
    f.ang += f.as * dt;
    tx = ptr.x + Math.cos(f.ang) * f.rad;
    ty = ptr.y + Math.sin(f.ang) * f.rad;
  } else {
    tx = f.hx + Math.sin(f.t * 0.01 + f.ph) * 70;
    ty = f.hy + Math.cos(f.t * 0.013 + f.ph) * 45;
  }
  f.vx += ((tx - f.x) * 0.0012 + rnd(-0.05, 0.05)) * dt;
  f.vy += ((ty - f.y) * 0.0012 + rnd(-0.05, 0.05)) * dt;
  f.vx *= 0.965;
  f.vy *= 0.965;
  f.x += f.vx * dt;
  f.y += f.vy * dt;
}

export function burstFireflies(from: Rect, n: number, w: number, h: number): Firefly[] {
  const out: Firefly[] = [];
  for (let k = 0; k < n; k++) {
    const f = newFirefly(from.x + from.w / 2, from.y + 30);
    f.vx = rnd(-2, 2);
    f.vy = -rnd(1, 3);
    f.hx = rnd(from.x, Math.max(from.x + 1, w));
    f.hy = rnd(h * 0.3, h * 0.9);
    f.life = BURST_LIFE;
    out.push(f);
  }
  return out;
}

let sprite: HTMLCanvasElement | null = null;
function glow(): HTMLCanvasElement | null {
  if (sprite) return sprite;
  if (typeof document === "undefined") return null;
  const c = document.createElement("canvas");
  c.width = c.height = 32;
  const g = c.getContext("2d");
  if (!g) return null;
  const grad = g.createRadialGradient(16, 16, 0, 16, 16, 16);
  grad.addColorStop(0, "rgba(240,255,150,.9)");
  grad.addColorStop(0.4, "rgba(220,255,120,.3)");
  grad.addColorStop(1, "rgba(220,255,120,0)");
  g.fillStyle = grad;
  g.fillRect(0, 0, 32, 32);
  sprite = c;
  return c;
}

export function createFireflies(): Effect {
  let flies: Firefly[] = [];
  let off: (() => void) | null = null;
  let size = { w: 0, h: 0 };

  return {
    id: "fireflies",
    step(ctx) {
      const { dt, w, h, pointer } = ctx;
      size = { w, h };
      if (!off) {
        off = seasonBus.on("burst", (e) => {
          if (e.kind === "firefly") flies.push(...burstFireflies(e.from, e.n, size.w, size.h));
        });
      }
      if (flies.filter((f) => f.life === undefined).length < budget(BASE, ctx.intensity) && Math.random() < SPAWN_CHANCE) {
        flies.push(newFirefly(rnd(0, w), rnd(h * 0.4, h)));
      }
      const alive: Firefly[] = [];
      for (const f of flies) {
        stepFirefly(f, pointer, dt);
        if (f.life !== undefined) {
          f.life -= dt;
          if (f.life <= 0) continue;
        }
        alive.push(f);
      }
      flies = alive;
    },
    draw(g, ctx) {
      const s = glow();
      for (const f of flies) {
        const b = 0.35 + 0.65 * Math.max(0, Math.sin(f.t * f.fq + f.ph));
        const fade = f.life !== undefined ? Math.min(1, f.life / 60) : 1;
        g.save();
        g.globalAlpha = b * fade * (inCalm(ctx.geo, f.x, f.y) ? CALM_ALPHA : 1);
        if (s) g.drawImage(s, f.x - 12, f.y - 12, 24, 24);
        g.fillStyle = "#FBFFD0";
        g.beginPath();
        g.arc(f.x, f.y, 1.3, 0, 6.3);
        g.fill();
        g.restore();
      }
    },
    count: () => flies.filter((f) => f.life === undefined).length,
    reset() {
      flies = [];
    },
    dispose() {
      off?.();
      off = null;
    },
  };
}
