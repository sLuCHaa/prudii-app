import { CALM_ALPHA, budget } from "../config";
import { inCalm } from "../geometry";
import type { Effect, FrameCtx, Intensity, Ledge } from "../types";

const CELL = 3;
const KERNEL: [number, number][] = [[-2, 0.25], [-1, 0.6], [0, 1], [1, 0.6], [2, 0.25]];
const MAX_BY_INTENSITY: Record<Intensity, number> = { subtle: 5, normal: 9, lots: 13 };
const FLAKE_BASE = 80;
const PUFF_CAP = 30;
const AVOID_R2 = 6400;

interface Flake {
  x: number;
  y: number;
  py: number;
  r: number;
  vy: number;
  vx: number;
  vy2: number;
  ph: number;
  nl: number;
  puff: boolean;
}

const rnd = (a: number, b: number) => a + Math.random() * (b - a);

export function maxSnow(i: Intensity, ledgeId: string): number {
  return MAX_BY_INTENSITY[i] * (ledgeId === "toolbar" ? 0.75 : 1);
}

export function addSnow(l: Ledge, cell: number, amount: number, max: number): void {
  for (const [o, f] of KERNEL) {
    const j = cell + o;
    if (j >= 0 && j < l.n) l.h[j] = Math.min(max, l.h[j] + amount * f);
  }
}

export function wipeSnow(l: Ledge, px: number, speed: number, dt: number): number {
  if (speed < 1.2) return 0;
  const j0 = Math.floor((px - l.x) / CELL);
  let got = 0;
  for (let j = j0 - 5; j <= j0 + 5; j++) {
    if (j < 0 || j >= l.n) continue;
    const f = 1 - Math.abs(j - j0) / 6;
    const take = Math.min(l.h[j], speed * 0.22 * f * dt);
    l.h[j] -= take;
    got += take;
  }
  return got;
}

export function landingCell(l: Ledge, x: number, prevY: number, y: number, max: number): number {
  if (x < l.x || x >= l.x + l.w) return -1;
  const j = Math.floor((x - l.x) / CELL);
  if (j >= l.n) return -1;
  const top = l.y - l.h[j];
  return prevY < top && y >= top && l.h[j] < max * 0.98 ? j : -1;
}

function mkFlake(x: number, y: number, puff: boolean): Flake {
  const r = puff ? rnd(0.8, 1.8) : Math.random() < 0.7 ? rnd(0.9, 2) : rnd(2, 3.2);
  return { x, y, py: y, r, vy: 0.3 + r * 0.28, vx: 0, vy2: puff ? rnd(-3, -1.2) : 0, ph: rnd(0, 6.3), nl: puff ? 25 : 0, puff };
}

function hasSnow(l: Ledge): boolean {
  for (let j = 0; j < l.n; j++) if (l.h[j] > 0.4) return true;
  return false;
}

export function drawCaps(g: CanvasRenderingContext2D, ledges: Ledge[], cap: string, stroke: string): void {
  g.fillStyle = cap;
  g.strokeStyle = stroke;
  g.lineWidth = 1;
  for (const l of ledges) {
    if (!hasSnow(l)) continue;
    g.beginPath();
    g.moveTo(l.x, l.y);
    for (let j = 0; j < l.n; j++) g.lineTo(l.x + j * CELL + CELL / 2, l.y - l.h[j]);
    g.lineTo(l.x + l.w, l.y);
    g.closePath();
    g.fill();
    g.beginPath();
    for (let j = 0; j < l.n; j++) {
      const y = l.y - l.h[j];
      if (j) g.lineTo(l.x + j * CELL + CELL / 2, y);
      else g.moveTo(l.x + CELL / 2, y);
    }
    g.stroke();
  }
}

export function fillStatic(ledges: Ledge[], i: Intensity): void {
  for (const l of ledges) {
    const max = maxSnow(i, l.id);
    for (let j = 0; j < l.n; j++) {
      l.h[j] = max * 0.55 * (0.8 + 0.2 * Math.sin(j * 0.7)) * Math.min(1, j / 4, (l.n - 1 - j) / 4);
    }
  }
}

export function createSnow(): Effect {
  let flakes: Flake[] = [];

  return {
    id: "snow",
    step(ctx: FrameCtx) {
      const { dt, geo, w, h, pointer } = ctx;
      const target = budget(FLAKE_BASE, ctx.intensity);
      let main = 0;
      let puffs = 0;
      for (const f of flakes) (f.puff ? puffs++ : main++);
      if (main < target && Math.random() < 0.5) flakes.push(mkFlake(rnd(-20, w + 20), -6, false));
      const wind = Math.sin(ctx.now / 4000) * 0.25;
      const mi = pointer?.inside === true ? pointer : null;

      const alive: Flake[] = [];
      for (const f of flakes) {
        f.ph += 0.02 * dt;
        f.vx *= 0.95;
        f.vy2 *= 0.94;
        f.x += (Math.sin(f.ph) * 0.35 + wind + f.vx) * dt;
        f.y += (f.vy + f.vy2) * dt;
        if (mi) {
          const dx = f.x - mi.x;
          const dy = f.y - mi.y;
          const d2 = dx * dx + dy * dy;
          if (d2 < AVOID_R2) {
            const k = 1 - Math.sqrt(d2) / 80;
            f.vx += (mi.vx * 0.05 + dx * 0.004) * k;
            f.vy2 += mi.vy * 0.035 * k;
          }
        }
        let dead = false;
        if (f.nl > 0) f.nl -= dt;
        else if (!inCalm(geo, f.x, f.y)) {
          for (const l of geo.ledges) {
            const j = landingCell(l, f.x, f.py, f.y, maxSnow(ctx.intensity, l.id));
            if (j >= 0) {
              addSnow(l, j, f.r * 0.5, maxSnow(ctx.intensity, l.id));
              dead = true;
              break;
            }
          }
        }
        f.py = f.y;
        if (f.y > h + 10 || f.x < -40 || f.x > w + 40) dead = true;
        if (!dead) alive.push(f);
      }
      flakes = alive;

      if (mi && mi.speed > 1.2) {
        for (const l of geo.ledges) {
          const max = maxSnow(ctx.intensity, l.id);
          if (mi.x < l.x - 14 || mi.x > l.x + l.w + 14 || mi.y < l.y - max - 18 || mi.y > l.y + 8) continue;
          const got = wipeSnow(l, mi.x, mi.speed, dt);
          const n = Math.min(6, Math.floor(got * 1.2));
          for (let k = 0; k < n && puffs < PUFF_CAP; k++, puffs++) {
            const p = mkFlake(mi.x + rnd(-12, 12), l.y - rnd(0, 6), true);
            p.vx = mi.vx * 0.25;
            flakes.push(p);
          }
        }
      }
    },
    draw(g, ctx) {
      drawCaps(g, ctx.geo.ledges, ctx.palette.cap, ctx.palette.capStroke);
      g.fillStyle = ctx.palette.flake;
      for (const f of flakes) {
        g.globalAlpha = inCalm(ctx.geo, f.x, f.y) ? CALM_ALPHA : 0.95;
        g.beginPath();
        g.arc(f.x, f.y, f.r, 0, 6.3);
        g.fill();
      }
      g.globalAlpha = 1;
    },
    staticFrame(g, ctx) {
      fillStatic(ctx.geo.ledges, ctx.intensity);
      drawCaps(g, ctx.geo.ledges, ctx.palette.cap, ctx.palette.capStroke);
    },
    count: () => flakes.length,
    reset() {
      flakes = [];
    },
  };
}
