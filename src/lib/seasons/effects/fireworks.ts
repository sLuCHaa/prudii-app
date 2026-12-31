import { CALM_ALPHA, FACTOR } from "../config";
import { fireworksWindow } from "../calendar";
import { inCalm } from "../geometry";
import type { Effect, Intensity } from "../types";

export interface Rocket { x: number; y: number; vx: number; vy: number }
export interface Spark { x: number; y: number; vx: number; vy: number; l: number; L: number; c: string; s: number }

const MAX_SPARKS = 700;
const RANGE: Record<Intensity, [number, number]> = { subtle: [1800, 3000], normal: [1200, 2400], lots: [600, 1200] };

const rnd = (a: number, b: number) => a + Math.random() * (b - a);

export function nextRocketDelay(i: Intensity): number {
  const [a, b] = RANGE[i];
  return rnd(a, b);
}

export function sparkCount(i: Intensity): number {
  return Math.round(34 * Math.min(1.6, FACTOR[i] + 0.3));
}

export function explode(x: number, y: number, i: Intensity, colors: string[]): Spark[] {
  const n = sparkCount(i);
  const c1 = colors[Math.floor(Math.random() * colors.length)];
  const c2 = colors[Math.floor(Math.random() * colors.length)];
  const out: Spark[] = [];
  for (let k = 0; k < n; k++) {
    const a = (k / n) * 6.28 + rnd(-0.05, 0.05);
    const v = rnd(1.4, 3.2);
    const L = rnd(55, 85);
    out.push({ x, y, vx: Math.cos(a) * v, vy: Math.sin(a) * v, l: L, L, c: Math.random() < 0.7 ? c1 : c2, s: rnd(1.1, 1.8) });
  }
  return out;
}

export function stepSpark(p: Spark, dt: number): boolean {
  p.vx *= 0.985;
  p.vy = p.vy * 0.985 + 0.035 * dt;
  p.x += p.vx * dt;
  p.y += p.vy * dt;
  p.l -= dt;
  return p.l > 0;
}

export function createFireworks(): Effect {
  let rockets: Rocket[] = [];
  let sparks: Spark[] = [];
  let wait = 60;
  let clock = 0;
  let open = false;
  let checked = -1;
  return {
    id: "fireworks",
    step(ctx) {
      clock += ctx.dt;
      if (checked < 0 || clock - checked >= 60) {
        checked = clock;
        open = fireworksWindow(new Date());
      }
      wait -= ctx.dt;
      if (wait <= 0) {
        wait = nextRocketDelay(ctx.intensity);
        if (open) rockets.push({ x: rnd(40, Math.max(41, ctx.w - 40)), y: ctx.h + 5, vx: rnd(-0.6, 0.6), vy: -rnd(6.5, 8.5) });
      }
      const next: Rocket[] = [];
      for (const r of rockets) {
        r.vy += 0.09 * ctx.dt;
        r.x += r.vx * ctx.dt;
        r.y += r.vy * ctx.dt;
        if (sparks.length < MAX_SPARKS) sparks.push({ x: r.x, y: r.y + 3, vx: rnd(-0.2, 0.2), vy: rnd(0.3, 0.8), l: rnd(12, 22), L: 22, c: "#FFD9A0", s: 1 });
        if (r.vy > -1.2) {
          if (sparks.length < MAX_SPARKS) sparks.push(...explode(r.x, r.y, ctx.intensity, ctx.palette.fireworks));
        } else next.push(r);
      }
      rockets = next;
      sparks = sparks.filter((p) => stepSpark(p, ctx.dt));
    },
    draw(g, ctx) {
      for (const p of sparks) {
        g.globalAlpha = Math.max(0, p.l / p.L) * (inCalm(ctx.geo, p.x, p.y) ? CALM_ALPHA : 1);
        g.fillStyle = p.c;
        g.beginPath();
        g.arc(p.x, p.y, p.s, 0, 6.3);
        g.fill();
      }
      g.fillStyle = "#FFE2B0";
      g.globalAlpha = 1;
      for (const r of rockets) {
        g.beginPath();
        g.arc(r.x, r.y, 1.8, 0, 6.3);
        g.fill();
      }
    },
    count: () => rockets.length + sparks.length,
    reset() {
      rockets = [];
      sparks = [];
      wait = 60;
    },
  };
}
