import type { Effect, PointerState } from "../types";

export const BUTTERFLY_IDLE_MS = 1400;
const FLEE_DIST = 7;
const SIT_DIST = 4;
const OFF = { x: 16, y: -14 };

export type ButterflyState = "away" | "fly" | "sit" | "flee";

export interface Butterfly {
  st: ButterflyState;
  x: number;
  y: number;
  vx: number;
  vy: number;
  t: number;
  sx: number;
  sy: number;
}

export const newButterfly = (): Butterfly => ({ st: "away", x: -100, y: -100, vx: 0, vy: 0, t: 0, sx: 0, sy: 0 });

export function stepButterfly(b: Butterfly, ptr: PointerState | null, w: number, h: number, dt: number): void {
  b.t += dt;
  const here = ptr !== null && ptr.inside;
  if (b.st === "away") {
    if (!ptr || !here || ptr.idleMs <= BUTTERFLY_IDLE_MS) return;
    b.st = "fly";
    b.x = ptr.x > w / 2 ? -20 : w + 20;
    b.y = 40 + Math.random() * Math.max(0, h * 0.5 - 40);
    b.vx = b.vy = 0;
    return;
  }
  if (b.st === "fly") {
    if (!ptr || !here || ptr.idleMs < 120) {
      b.st = "flee";
      return;
    }
    const dx = ptr.x + OFF.x - b.x;
    const dy = ptr.y + OFF.y - b.y;
    const d = Math.hypot(dx, dy) || 1;
    b.vx += ((dx / d) * 0.35 + Math.sin(b.t * 0.15) * 0.25) * dt;
    b.vy += ((dy / d) * 0.35 + Math.cos(b.t * 0.21) * 0.3) * dt;
    b.vx *= 0.9;
    b.vy *= 0.9;
    b.x += b.vx * dt;
    b.y += b.vy * dt;
    if (d < SIT_DIST) {
      b.st = "sit";
      b.sx = ptr.x;
      b.sy = ptr.y;
      b.x = ptr.x + OFF.x;
      b.y = ptr.y + OFF.y;
    }
    return;
  }
  if (b.st === "sit") {
    if (!ptr || !here || Math.hypot(ptr.x - b.sx, ptr.y - b.sy) > FLEE_DIST) {
      b.st = "flee";
      b.vx = (b.x > w / 2 ? 1 : -1) * 2.5;
      b.vy = -2.5;
    }
    return;
  }
  b.vy -= 0.04 * dt;
  b.vx *= 1 + 0.01 * dt;
  b.x += b.vx * dt + Math.sin(b.t * 0.3) * 0.6;
  b.y += b.vy * dt;
  if (b.y < -30 || b.x < -40 || b.x > w + 40) b.st = "away";
}

function drawButterfly(g: CanvasRenderingContext2D, b: Butterfly, dark: boolean): void {
  const flap = b.st === "sit" ? 0.55 + 0.45 * Math.cos(b.t * 0.04) ** 8 : 0.25 + 0.75 * Math.abs(Math.cos(b.t * 0.45));
  g.save();
  g.translate(b.x, b.y);
  g.rotate(b.st === "sit" ? -0.15 : Math.max(-0.6, Math.min(0.6, b.vx * 0.15)));
  for (const sgn of [-1, 1]) {
    g.save();
    g.scale(sgn * flap, 1);
    g.fillStyle = dark ? "#F2A65A" : "#E8893A";
    g.beginPath();
    g.ellipse(5, -3, 6, 4.6, -0.5, 0, 6.3);
    g.fill();
    g.fillStyle = dark ? "#B79BF0" : "#8E6FD8";
    g.beginPath();
    g.ellipse(4, 3.2, 4, 3, 0.4, 0, 6.3);
    g.fill();
    g.fillStyle = "rgba(255,255,255,.6)";
    g.beginPath();
    g.arc(6.5, -4, 1.2, 0, 6.3);
    g.fill();
    g.restore();
  }
  g.strokeStyle = dark ? "#ddd" : "#3a2a20";
  g.lineWidth = 1.6;
  g.beginPath();
  g.moveTo(0, -5);
  g.lineTo(0, 5);
  g.stroke();
  g.lineWidth = 0.7;
  g.beginPath();
  g.moveTo(0, -5);
  g.quadraticCurveTo(-2, -9, -3, -10);
  g.moveTo(0, -5);
  g.quadraticCurveTo(2, -9, 3, -10);
  g.stroke();
  g.restore();
}

export function createButterfly(): Effect {
  const b = newButterfly();
  return {
    id: "butterfly",
    step(ctx) {
      stepButterfly(b, ctx.pointer, ctx.w, ctx.h, ctx.dt);
    },
    draw(g, ctx) {
      if (b.st !== "away") drawButterfly(g, b, ctx.dark);
    },
    count: () => (b.st === "away" ? 0 : 1),
    reset() {
      Object.assign(b, newButterfly());
    },
  };
}
