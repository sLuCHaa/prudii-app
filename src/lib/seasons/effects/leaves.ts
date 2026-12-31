import { CALM_ALPHA, budget } from "../config";
import { inCalm } from "../geometry";
import { seasonBus } from "../bus";
import { PETAL_COLORS } from "../palette";
import type { Effect, FrameCtx, Intensity, PointerState, Rect } from "../types";

const BASE = 15;
const MAX_SPEED = 12;
const SPAWN_CHANCE = 0.07;
const START_PILE = 20;
const SWEEP_R = 28;

export const PILE_CAP: Record<Intensity, number> = { subtle: 24, normal: 44, lots: 80 };

export interface Flyer {
  x: number;
  y: number;
  vx: number;
  vy: number;
  fall: number;
  s: number;
  rot: number;
  vr: number;
  fl: number;
  t: number;
  fq: number;
  sw: number;
  c: string;
  sh: 0 | 1;
  ns: number;
  burst?: boolean;
  fade?: number;
}

export interface Resting {
  x: number;
  oy: number;
  rot: number;
  s: number;
  c: string;
  sh: 0 | 1;
}

export type LeavesEffect = Effect & { pileCount(): number; dispose(): void };

const BURST_FADE_AFTER = 400;
const BURST_FADE_STEP = 0.02;

const rnd = (a: number, b: number) => a + Math.random() * (b - a);
const pick = <T,>(a: T[]): T => a[Math.floor(Math.random() * a.length)];

function mkFlyer(kind: "leaf" | "petal", x: number, y: number, colors: string[]): Flyer {
  const petal = kind === "petal";
  return {
    x,
    y,
    vx: rnd(-0.5, 0.5),
    vy: rnd(0.3, 0.8),
    fall: petal ? rnd(0.4, 0.8) : rnd(0.7, 1.2),
    s: petal ? rnd(3.2, 5.5) : rnd(6, 10.5),
    rot: rnd(0, 6.3),
    vr: rnd(-0.04, 0.04),
    fl: rnd(0, 6.3),
    t: rnd(0, 500),
    fq: rnd(0.015, 0.03),
    sw: petal ? rnd(0.5, 1.1) : rnd(0.7, 1.5),
    c: pick(colors),
    sh: Math.random() < 0.5 ? 1 : 0,
    ns: 0,
  };
}

export function gust(p: Flyer, ptr: PointerState, dt: number, radius = 130): void {
  const d = Math.hypot(p.x - ptr.x, p.y - ptr.y);
  if (d >= radius) return;
  const f = 1 - d / radius;
  p.vx += ptr.vx * 0.09 * f * dt;
  p.vy += (ptr.vy * 0.07 - ptr.speed * 0.02) * f * dt;
  p.vr += ptr.vx * 0.002 * f;
}

export function stepFlyer(p: Flyer, wind: number, dt: number): void {
  p.t += dt;
  p.vy += (p.fall - p.vy) * 0.03 * dt;
  p.vx += (Math.sin(p.t * p.fq + p.fl) * p.sw + wind * 2 - p.vx) * 0.04 * dt;
  const sp = Math.hypot(p.vx, p.vy);
  if (sp > MAX_SPEED) {
    p.vx *= MAX_SPEED / sp;
    p.vy *= MAX_SPEED / sp;
  }
  p.x += p.vx * dt;
  p.y += p.vy * dt;
  p.vr *= 0.99;
  p.rot += (p.vr + p.vx * 0.01) * dt;
  p.fl += 0.04 * dt * (1 + Math.abs(p.vx) * 0.3);
  if (p.ns > 0) p.ns -= dt;
}

export function pileY(slot: Rect, count: number, x: number): number {
  const hw = slot.w / 2 - 10;
  const q = (x - (slot.x + slot.w / 2)) / hw;
  const hg = Math.min(slot.h - 22, 5 + count * 0.42);
  return slot.y + slot.h - 6 - hg * Math.max(0, 1 - q * q);
}

export function sweepPile(pile: Resting[], ptr: PointerState, slot: Rect): Flyer[] {
  const out: Flyer[] = [];
  if (ptr.speed < 2) return out;
  if (ptr.x < slot.x - 6 || ptr.x > slot.x + slot.w + 6 || ptr.y < slot.y - 6 || ptr.y > slot.y + slot.h + 6) return out;
  const n = pile.length;
  for (let i = n - 1; i >= 0; i--) {
    const l = pile[i];
    const y = pileY(slot, n, l.x) + l.oy;
    if (Math.hypot(l.x - ptr.x, y - ptr.y) >= SWEEP_R) continue;
    pile.splice(i, 1);
    const p = mkFlyer("leaf", l.x, y, [l.c]);
    Object.assign(p, { s: l.s, sh: l.sh, rot: l.rot, vx: ptr.vx * 0.7 + rnd(-1, 1), vy: ptr.vy * 0.4 - rnd(2, 4.5), ns: 50 });
    out.push(p);
  }
  return out;
}

function leafPath(g: CanvasRenderingContext2D, sh: number, s: number): void {
  g.beginPath();
  if (sh) {
    for (let k = -1; k <= 1; k++) {
      g.save();
      g.rotate(k * 0.75);
      g.moveTo(0, 0);
      g.quadraticCurveTo(s * 0.45, -s * 0.5, 0, -s * (k ? 0.85 : 1.1));
      g.quadraticCurveTo(-s * 0.45, -s * 0.5, 0, 0);
      g.restore();
    }
  } else {
    g.moveTo(0, -s);
    g.quadraticCurveTo(s * 0.75, -s * 0.15, 0, s);
    g.quadraticCurveTo(-s * 0.75, -s * 0.15, 0, -s);
  }
}

export function burstPetals(from: Rect, n: number): Flyer[] {
  const out: Flyer[] = [];
  for (let k = 0; k < n; k++) {
    const p = mkFlyer("petal", from.x + from.w / 2 + rnd(-8, 8), from.y + 18, PETAL_COLORS);
    Object.assign(p, { vx: rnd(-2.5, 2.5), vy: -rnd(2, 4.5), t: 0, burst: true, fade: 1 });
    out.push(p);
  }
  return out;
}

function drawOne(g: CanvasRenderingContext2D, p: Flyer, petal: boolean, alpha: number): void {
  g.save();
  g.translate(p.x, p.y);
  g.rotate(p.rot);
  g.scale(Math.max(0.15, Math.abs(Math.cos(p.fl))), 1);
  g.globalAlpha = alpha;
  g.fillStyle = p.c;
  if (petal) {
    g.beginPath();
    g.moveTo(0, -p.s);
    g.bezierCurveTo(p.s * 0.9, -p.s * 0.6, p.s * 0.6, p.s * 0.8, 0, p.s);
    g.bezierCurveTo(-p.s * 0.6, p.s * 0.8, -p.s * 0.9, -p.s * 0.6, 0, -p.s);
    g.fill();
  } else {
    leafPath(g, p.sh, p.s);
    g.fill();
    g.strokeStyle = "rgba(80,40,10,.35)";
    g.lineWidth = 0.8;
    g.beginPath();
    g.moveTo(0, p.sh ? 3 : p.s);
    g.lineTo(0, -p.s * 0.7);
    g.stroke();
  }
  g.restore();
}

export function createLeaves(kind: "leaf" | "petal"): LeavesEffect {
  const petal = kind === "petal";
  let fliers: Flyer[] = [];
  let pile: Resting[] = [];
  let primed = false;
  let off: (() => void) | null = null;

  const prime = (slot: Rect, colors: string[], cap: number) => {
    primed = true;
    const n = Math.min(START_PILE, cap);
    for (let k = 0; k < n; k++) {
      pile.push({ x: rnd(slot.x + 18, slot.x + slot.w - 18), oy: -rnd(0, 3), rot: rnd(0, 6.3), s: rnd(6, 10), c: pick(colors), sh: Math.random() < 0.5 ? 1 : 0 });
    }
  };

  return {
    id: petal ? "petals" : "leaves",
    step(ctx: FrameCtx) {
      const { dt, geo, w, h, pointer, palette } = ctx;
      const colors = petal ? palette.petals : palette.leaves;
      const slot = petal ? null : geo.slot;
      const cap = PILE_CAP[ctx.intensity];
      if (slot && !primed) prime(slot, colors, cap);
      if (petal && !off) {
        off = seasonBus.on("burst", (b) => {
          if (b.kind === "petal") fliers.push(...burstPetals(b.from, b.n));
        });
      }

      if (fliers.filter((p) => !p.burst).length < budget(BASE, ctx.intensity) && Math.random() < SPAWN_CHANCE) {
        const overSide = slot !== null && Math.random() < 0.4;
        const x = overSide ? rnd(slot.x, slot.x + slot.w) : rnd(petal ? -10 : 0, w);
        fliers.push(mkFlyer(kind, x, petal ? -10 : -16, colors));
      }

      const wind = Math.sin(ctx.now / 4000) * 0.25;
      const mi = pointer?.inside === true ? pointer : null;
      const alive: Flyer[] = [];
      for (const p of fliers) {
        if (mi) gust(p, mi, dt);
        stepFlyer(p, wind, dt);
        if (p.burst && p.t > BURST_FADE_AFTER) {
          p.fade = (p.fade ?? 1) - BURST_FADE_STEP * dt;
          if (p.fade <= 0) continue;
        }
        if (
          slot && p.ns <= 0 && p.vy > 0 && pile.length < cap &&
          p.x > slot.x + 12 && p.x < slot.x + slot.w - 12 && p.y >= pileY(slot, pile.length, p.x)
        ) {
          pile.push({ x: p.x, oy: -rnd(0, 3), rot: p.rot, s: p.s, c: p.c, sh: p.sh });
          continue;
        }
        if (p.y > h + 20 || p.x < -60 || p.x > w + 60) continue;
        alive.push(p);
      }
      fliers = alive;
      if (mi && slot) fliers.push(...sweepPile(pile, mi, slot));
    },
    draw(g, ctx) {
      const slot = petal ? null : ctx.geo.slot;
      if (slot) {
        const n = pile.length;
        for (const l of pile) {
          const p = { x: l.x, y: pileY(slot, n, l.x) + l.oy, rot: l.rot, s: l.s, c: l.c, sh: l.sh, fl: 0 } as Flyer;
          drawOne(g, p, false, 1);
        }
      }
      for (const p of fliers) drawOne(g, p, petal, (inCalm(ctx.geo, p.x, p.y) ? CALM_ALPHA : 1) * (p.fade ?? 1));
      g.globalAlpha = 1;
    },
    count: () => fliers.filter((p) => !p.burst).length,
    pileCount: () => pile.length,
    dispose() {
      off?.();
      off = null;
    },
    reset() {
      fliers = [];
      pile = [];
      primed = false;
    },
  };
}
